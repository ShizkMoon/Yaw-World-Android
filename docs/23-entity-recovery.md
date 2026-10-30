# entity 包恢复：为什么之前拿不到、这次怎么拿到（2026-10-30）

## 结论

`com.zjwh.android_wh_physicalfitness.entity.**` 已经从运行进程内存里完整取回：

| 产物 | 大小 | version | class_defs | 其中 entity 类 |
| --- | --- | --- | --- | --- |
| `analysis/dump/business-entity.dex` | 9,370,148 B | 038 | **8388** | **502** |
| 反编译树 | — | — | — | `analysis/jadx-entity/`（4548 个 .java） |

主键类全部可读：`entity.database.UserInfo`（57 字段 / 57 setter）、
`entity.UploadFormatEntity`（47 字段 / 48 setter）、`entity.TeacherResModel`、`TeaClassResModel`、
`ClassResModel`、`StuClassResModel`、`StudentResModel`、`mine.BaseUserInfoEntity`、`mine.StudentBean`、
`HomePageInfo`、`SingleSemesterRunInfo`、`AllSemesterRunInfo`、
`sport.RunHistoryBean`、`sport.RunHistoryDetailBean` 等。

字段表已并入 `docs/16-endpoint-coverage.md` §9。原始命令与日志见
`analysis/findings/2026-10-30-entity-recovery.md`。

## 1. 为什么之前缺 entity

静态 `classes.dex` 是 NIS 壳（`class_defs_size=30`，payload 71 MB）。
之前从内存取到的 `analysis/dump/business.dex`（8,958,176 B / 8,838 class_defs）
**只有 16 个 entity 类**，`entity` 包的名字在里面只以字符串形式出现。

原因不是「entity 走独立的 InMemoryDexClassLoader」，而是：

> **壳按阶段下发了两个互不重叠的 business dex 镜像。**

这次同一进程里同时 carve 到：

| 地址 | size | class_defs | 内容 |
| --- | --- | --- | --- |
| `0x7800850645d0` | 9,370,148 | 8388 | **entity 镜像**：502 个 entity 类，0 个 ViewModel |
| `0x780085956f20` | 8,958,176 | 8838 | 旧 `business.dex`：16 个 entity 类，349 个 ViewModel |

两份类集合交集为 **0**。所以不存在「一份完整 dex」可以直接取；要拼覆盖必须两份都留。

之前那次扫描只 carve 到了后者，是因为壳把 entity 镜像放进 `[anon:scudo:secondary]`
里更早/更晚的一次分配，而当时（a）app 处于崩溃循环，entity 镜像根本没被解出来，
（b）carver 的「magic 被抹掉」分支有 bug，只认 `dex\n` 开头，漏掉 `038\0` 变体。

## 2. 走的哪条路

优先级 1（`DexClassLoader` / `InMemoryDexClassLoader` / `BaseDexClassLoader` 落盘目录）走不通：

- 真机 `0586D49041A00540`：`adb shell` 是 `uid=2000(shell)`，**没有 root**；包 non-debuggable，
  `run-as` 不可用。`/data/data/<pkg>/code_cache`、`files`、`app_*` 读不了。
- frida 路线放弃：frida 17.19.0 CLI 能 spawn 但不输出 agent 日志；python bindings 在 Nix 的
  python 下 `Segmentation fault`（`_frida.abi3.so`）。时间成本不划算。

最终走**路线 2**：`emulator-5556`（`sdk_gphone64_x86_64`，API 36）有 `adb root`，
直接读 `/proc/<pid>/mem`，用自写的 Go carver 扫。

## 3. 步骤

### 3.1 先让 app 活下来

模拟器上 app 一直 SIGABRT：

```
E/libndk_translation: Unknown x86_64 sa_restorer in host sigaction!
```

栈在 `com.uc.crashsdk` 注册 guest signal handler。删 tbs prefs、`setprop wrap.*` 都无效
（wrap 还会让 arm64-only 的 `libmmkv.so` 打不开：`EM_AARCH64 (183) instead of EM_X86_64 (62)`）。

有效做法：

```bash
adb -s emulator-5556 shell pm clear com.zjwh.android_wh_physicalfitness
adb -s emulator-5556 shell am start -n com.zjwh.android_wh_physicalfitness/.mvi.splash.SplashActivity
```

`pm clear` 后进程稳定存活，entity 镜像在启动阶段就已注入。

### 3.2 修 carver 的 magic-stripped 分支

`tools/memdump/main.go` 原来只认 `dex\n` / `cdex`。NIS 壳会把前 4 字节 `dex\n` 抹掉，
文件从 `038\0` 开始，所以要在 `NNN\0` 地址读 `file_size-4` 字节再补回 `dex\n`：

```go
if kind == 3 {
    body := make([]byte, size-4)
    if _, err := mem.ReadAt(body, int64(at)); err != nil && err != io.EOF {
        continue
    }
    blob = append([]byte("dex\n"), body...)
}
```

（第一版把基址算成 `i + hdrOff`，读错位置，候选 0 个；修正后立刻命中。）

### 3.3 扫描

```bash
adb -s emulator-5556 shell 'P=$(pidof com.zjwh.android_wh_physicalfitness); \
  timeout 120 /data/local/tmp/memdump5 --find "UserInfo" $P /data/local/tmp/memdex5'
```

carver 按 `maps` 逐段读 `/proc/<pid>/mem`（1 MB 分块），识别三种形态
（`dex\n` / `cdex` / 抹 magic 的 `NNN\0`），用 `file_size`+`header_size=0x70`+`endian=0x12345678`
做头校验，再对 `blob[12:]` 算 adler32 与 `blob[8:12]` 比对，按前 1 MB 的 FNV 去重。

输出 67 个候选（其余是 framework jar 和其他 scudo 镜像），关键三行：

```
carved addr=0x780080c00040 size=71061232 ver=035 class_defs=30   find_hits=1/1
carved addr=0x7800850645d0 size=9370148  ver=038 class_defs=8388 find_hits=1/1
carved addr=0x780085956f20 size=8958176  ver=038 class_defs=8838 find_hits=1/1
total_carved=67
```

### 3.4 固化 + 反编译

```bash
cp analysis/extracts/memdex5/memdex5/carve_7800850645d0_038.dex analysis/dump/business-entity.dex
jadx -j 8 --no-res -d analysis/jadx-entity analysis/dump/business-entity.dex
```

jadx 报 `finished with errors, count: 14`——合并镜像里有重复/越界 proto 参数，jadx 跳过这些方法，
不影响类输出。`analysis/jadx-entity/sources` 下 4548 个 java，`entity/` 下 411 个。

`analysis/dump/`、`analysis/extracts/`、`analysis/jadx-entity/` 均在 `.gitignore` 里。

## 4. 恢复了多少 / 还缺什么

| 指标 | 数值 |
| --- | --- |
| entity 镜像 class_defs | 8388 |
| 其中 `entity/**` | **502** |
| 旧 business.dex 中 `entity/**` | 16 |
| entity 镜像 + business.dex 并集 | 17,226 类（交集 0） |
| entity 镜像引用的 zjwh 描述符 | 1591，未定义 201，**缺 entity 类 0 个** |
| business 镜像引用的 zjwh 描述符 | 5897，并集后仍缺 15 个 |

仍缺（非 entity）：

- `R$anim/R$array/R$attr/R$color/R$dimen/R$drawable/R$id/R$layout/R$mipmap/R$raw/R$string/R$style/R$styleable`
  —— 资源 id 类，静态 `resources.arsc` 侧已有，不影响协议分析。
- `activity/RunPlanActivity`、`activity/mine/AboutUsActivity` —— 两份镜像都没定义，可能在第三个阶段镜像里，
  与「登录 + 跑步 + 选课」两个目标功能无关。

## 5. 对后续工作的影响

- 响应模型不再需要猜：`docs/16-endpoint-coverage.md` §9 的字段表全部来自反编译。
- `BasicBean` 的 JSON 信封确认是 `data` / `error`（alt `status`/`code`/`resultCode`）/
  `message`（alt `msg`/`desc`），之前文档里按 `errorCode`/`errorMsg` 写的字段名需要按
  `@SerializedName` 走线上 key。
- `UploadFormatEntity` 的字段名就是上传体 key（Gson 默认，无 `@SerializedName`），
  跑步记录上传的 `totalDis`/`totalTime`/`validDis`/`validTime`/`signature`/`geeToken` 等可直接对照。
