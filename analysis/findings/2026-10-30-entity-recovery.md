# 2026-10-30 entity 包恢复：原始命令与日志摘录

设备：`emulator-5556`（`sdk_gphone64_x86_64`，Android 16 / API 36，`adb root` 可用）。
另一台真机 `0586D49041A00540`（`25032RP42C`）同时在线，**shell 无 root**，`run-as` 不可用（non-debuggable），
本次未使用。

工具：`tools/memdump/main.go`（Go，CGO_ENABLED=0，GOARCH=amd64），推到 `/data/local/tmp/memdump5`。
产物：`analysis/extracts/memdex5/memdex5/`（67 个 carve 文件），其中主产物
`carve_7800850645d0_038.dex` → 复制为 `analysis/dump/business-entity.dex`。

---

## 1. 前置：app 在模拟器上崩溃循环，先修活

现象（logcat，连续多次）：

```
F/libc    : Fatal signal 6 (SIGABRT) ... in tid 13xxx (Thread-13)
E/libndk_translation: Unknown x86_64 sa_restorer in host sigaction!
```

栈回溯到 `com.uc.crashsdk` / `UMCrash.init` 注册 guest signal handler：libndk_translation 不认识
arm64 侧给的 `sa_restorer`，于是 abort。这是模拟器翻译层限制，不是包的问题。

试过且无效：

- 删 tbs（X5）prefs 目录
- `setprop wrap.com.zjwh.android_wh_physicalfitness ...` —— 反而更糟：

```
dlopen failed: library "libmmkv.so" ... EM_AARCH64 (183) instead of EM_X86_64 (62)
```

（wrap 模式让进程不再走 arm64 翻译，arm64-only 的 `libmmkv.so` 直接打不开，属性已回滚。）

有效：

```bash
adb -s emulator-5556 shell pm clear com.zjwh.android_wh_physicalfitness
adb -s emulator-5556 shell am start -n com.zjwh.android_wh_physicalfitness/.mvi.splash.SplashActivity
```

`pm clear` 之后进程能稳定存活，entity 包在启动阶段即被注入到堆里。

## 2. 推工具并扫描

```bash
cd tools/memdump && CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -o memdump .
adb -s emulator-5556 push memdump /data/local/tmp/memdump5
adb -s emulator-5556 shell 'chmod 755 /data/local/tmp/memdump5'
```

扫描（root 身份读 `/proc/<pid>/mem`）：

```bash
adb -s emulator-5556 shell 'P=$(pidof com.zjwh.android_wh_physicalfitness); \
  timeout 120 /data/local/tmp/memdump5 --find "UserInfo" $P /data/local/tmp/memdex5'
```

关键输出（`--find` 命中行，其余 64 行是 framework/其他 scudo 镜像）：

```
carved addr=0x780080c00040 size=71061232 ver=035 class_defs=30   find_hits=1/1
carved addr=0x7800850645d0 size=9370148  ver=038 class_defs=8388 find_hits=1/1
carved addr=0x780085956f20 size=8958176  ver=038 class_defs=8838 find_hits=1/1
...
total_carved=67
```

三者的含义：

| 地址 | size | class_defs | 是什么 |
| --- | --- | --- | --- |
| `0x780080c00040` | 71,061,232 | 30 | 静态 `classes.dex` 的 NIS 壳（payload 容器） |
| `0x7800850645d0` | 9,370,148 | 8388 | **entity 镜像**（business 变体，含 entity 包） |
| `0x780085956f20` | 8,958,176 | 8838 | 之前已有的 `business.dex`（不含 entity 包） |

两个 business 变体 `class_defs` 不同（8388 vs 8838）、类集合**零重叠**，说明壳是按阶段给两份不同的
dex 镜像，不是同一份加了些类。

## 3. 回拉与固化

```bash
adb -s emulator-5556 pull /data/local/tmp/memdex5 analysis/extracts/memdex5/
cp analysis/extracts/memdex5/memdex5/carve_7800850645d0_038.dex analysis/dump/business-entity.dex
md5sum analysis/dump/business-entity.dex analysis/extracts/memdex5/memdex5/carve_7800850645d0_038.dex
# 53e806d631a65f4c8e95efda5c9434be  两份一致
```

header（`tools/dexparse/dexparse.py summary`）：

```json
{"version":"038","file_size":9370148,"class_defs":8388,"strings":62335,"methods":58235,"fields":60627}
```

## 4. 验证

```bash
jadx -j 8 --no-res -d analysis/jadx-entity analysis/dump/business-entity.dex
# INFO - progress: 2378 of 2483 (95%)
# ERROR - finished with errors, count: 14
```

14 个错误来自合并镜像的重复/越界 proto 参数（jadx 跳过这些方法），不影响类输出。
`find analysis/jadx-entity/sources -name '*.java' | wc -l` → 4548；
其中 `entity/` 下 411 个 java 文件。

逐个类核对（`dexparse.methods_of` / `fields_of`）：

```
UserInfo;                  methods=119 setters= 57 getters= 40   fields=57
UploadFormatEntity;        methods=101 setters= 48 getters= 45   fields=47
TeacherResModel;           methods= 22 setters=  5 getters=  5
TeaClassResModel;          methods= 26 setters=  6 getters=  6
ClassResModel;             methods= 23 setters=  5 getters=  5
SingleSemesterRunInfo;     methods=  7
HomePageInfo;              methods= 28 setters= 13 getters= 10
AllSemesterRunInfo;        methods=  5
StuClassResModel;          methods=  6
```

jadx 输出文件存在性：

```
analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/database/UserInfo.java
analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/UploadFormatEntity.java
analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/SingleSemesterRunInfo.java
analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/mine/BaseUserInfoEntity.java
analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/sport/RunHistoryDetailBean.java
...
```

（交接说明里写的「45 个 setter」在 dex 里实际是 **48 个** `set*` 方法 / 47 个字段；
`UserInfo` 是 57 个 setter / 57 个字段。以 dex 为准。）

## 5. 覆盖率差集

```python
refs = {s for s in dex.strings if s.startswith('Lcom/zjwh/android_wh_physicalfitness/') and s.endswith(';')}
```

| 镜像 | 引用的 zjwh 描述符 | 在两份镜像并集中仍缺 |
| --- | --- | --- |
| entity 镜像 | 1591 | 11 |
| business 镜像 | 5897 | 15 |

剩余缺失全部是 `R$anim/R$color/R$dimen/R$drawable/R$id/R$integer/R$layout/R$mipmap/R$raw/R$string/R$style`
（外加 business 侧的 `R$array/R$attr/R$styleable`、`activity/RunPlanActivity`、`activity/mine/AboutUsActivity`）。
**没有任何 `entity/**` 描述符缺失**——entity 包已完整。
