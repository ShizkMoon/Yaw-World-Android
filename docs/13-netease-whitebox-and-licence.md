# 易盾白盒加密：放行条件与最小许可证包

日期：2026-10-29。设备：小米平板 `25032RP42C`（`jinghu`），Android 17 / SDK 37，
arm64-v8a，**非 root**。所有结论都来自在这台真机上的对照实验，命令可复现。

## 结论先行

`com.netease.NetSecKit.interfacejni.SecruityInfo` 可以直接在第三方 App 里复用，
不需要 root、不需要原包名、不需要 Frida。它判定宿主是否合法的依据是：

1. 只回调一个 Java 方法 —— `Context.getApplicationInfo()`；
2. 自己打开 `ApplicationInfo.sourceDir` 指向的 zip，读 **APK Signing Block** 里的
   签名证书；
3. 再按名字取 `assets/pic_error_78219.png` 并做内容校验。

把 `sourceDir` 指向一份 677 KB 的"许可证 APK"（官方签名块 + 该资源），并把
`packageName` / `processName` / `getPackageName()` 伪装成官方包名，就能拿到真实密文。

实测输出（真机，冷启动后第一次调用）：

```
I SECPROBE: ENC={"d":"...","h":"b2d5c09f33b49569aa4634411ce7aed6","k":"...","p":"101","t":"0"}
I SECPROBE: ENC1={"d":"...","h":"...","p":"101","t":"1"}
I SECPROBE: WB=D9BAD9376AEF9B1D5B2F5CF299F7B6F2
I SECPROBE: SIG=590428673CBEA18254D6596DFA7B8ED4FA0FC5C0
I SECPROBE: WBS=8774D3EED4025F96A138E59055F7F31ACEC3E594
```

同一明文两次加密：`d` 相同、`k` 不同（key wrap 带随机数），不是确定性签名。

## 排除掉的假设

逐个做对照，避免把"能跑"归因错：

| 变量 | 做法 | 结果 |
| --- | --- | --- |
| debuggable | 同一份代码构建 `isDebuggable=false` release | 仍全空 → 排除 |
| 内存 dex 加载 | 把 SDK dex 塞进 APK 当 `classes2.dex`，走 PathClassLoader | 仍全空 → 排除 |
| targetSdk / 版本号 | targetSdk 33、versionCode 407、versionName 7.3.93 | 仍全空 → 排除 |
| 包名（单独） | applicationId 改成官方包名 | 仍全空 → 包名不是充分条件 |
| libndk 翻译层 | x86_64 AVD + libndk | 也全空 → 不是翻译层独有的问题 |
| APK 整体哈希 | 改中间 1 字节 / 清零 20 MB / 加 1 MB 填充 | **都能过** → 不校验整包 |
| 中央目录 | 改 CD 里的一个字节 | **能过** → 不校验 CD |
| 文件尺寸 | 官方包 +1 MB 填充 | **能过** → 不校验尺寸 |
| AssetManager | `SpyContext` 记录 `getAssets()` | 从未被调用 → 不用 AssetManager |

`SpyContext`（`tools/secprobe/.../SpyContext.kt`）把 Context 的每个访问器都打日志，
失败时唯一出现的回调是：

```
I SECPROBE_CTX: getApplicationInfo -> pkg=com.zjwh... src=/data/app/.../base.apk flags=...
I SECPROBE: ENC=
```

## 关键实验：把 sourceDir 换成官方 APK

`SpyContext.getApplicationInfo()` 返回一份 `ApplicationInfo` 拷贝，只改
`sourceDir` / `publicSourceDir` 指向磁盘上的官方 APK：

```
I SECPROBE_CTX: getApplicationInfo -> SPOOFED src=.../official.apk size=330321806
I SECPROBE: ENC={"d":"AqniiKbVcqbHMz7Dbw4tVl62UmLbcQmbi+FcVwS4q7QLTSMw5PyHDzSs6DibGIum...
```

第一次拿到非空密文。之后按 `logcat` 里的崩溃栈确认：`getCheckValue()` /
`getFingerPrint()` 会去取 WiFi 信息，在 Android 17 上把进程 SIGSEGV，属于该 SDK 的
兼容性问题，`headerSign` 用不到这两个接口，客户端不调用即可。

## 缩小到 677 KB：binary search 记录

对官方 APK 的 650 个 `assets/*` 条目做二分删除（`tools/apksig-embed/drop_asset_slice.py`），
每轮重建 zip + 贴回官方签名块 + 装机实测：

| 删除范围 | 结果 |
| --- | --- |
| `lib/*` + `classes.dex` | PASS（87 MB） |
| 再加 `assets/flutter_assets/*`、`assets/*.tflite`、`res/*` | PASS（23 MB） |
| `assets[0:251]`、`[251:313]`、`[313:344]` | PASS |
| `assets[347]`（nedata.db）、`[348]`（nedig.properties） | PASS |
| `assets[349:353]` | PASS |
| `assets[349:356]` | FAIL |
| `assets[353]`（pic_error_78219.png） | FAIL |

最后定位到 `assets/pic_error_78219.png`。用合成包验证它的作用：

| 包内容 | 结果 |
| --- | --- |
| 官方 manifest + arsc + pic_error + 签名块 | PASS |
| 官方 manifest + pic_error + 签名块 | PASS（702 KB） |
| 仅 pic_error + 签名块 | PASS（677 KB） |
| 同内容改名为 `assets/other.png` | FAIL → 名字固定 |
| 同尺寸全零内容 | FAIL → 内容参与校验 |
| 真内容翻 1 字节（offset 16 / 1000） | PASS |
| 真内容截短 1 字节 | PASS |
| 1.2 MB 随机内容 | FAIL |
| 前 16 字节真 + 其余全零 | FAIL |

读起来像是"这个资源被当作指纹的一部分，但校验是模糊的"。结论只需要一条：**必须带
官方原样的 `assets/pic_error_78219.png`**。没有继续深挖它具体怎么参与派生，因为
677 KB 的许可证包已经足够小，可以直接随客户端分发。

## 身份伪装范围

只改 `sourceDir` 不够（`applicationId` 换成 `com.campusrun.client` 时仍返回空串）。
实测需要同时满足：

- `ApplicationInfo.sourceDir` / `publicSourceDir` → 许可证 APK
- `ApplicationInfo.packageName` → `com.zjwh.android_wh_physicalfitness`
- `ApplicationInfo.processName` → 同上
- `ApplicationInfo.dataDir` → `/data/user/0/com.zjwh.android_wh_physicalfitness`
- `Context.getPackageName()` → 同上
- `nativeLibraryDir` 保持真实值（SDK 从自己的 APK 里加载 `.so`）

这样客户端可以保留自己的 `applicationId`，不必和官方 App 抢包名。

## 复现

```bash
# 1. 生成许可证包（677 KB）
./tools/make-license.sh                       # → client/app/src/main/assets/license.apk

# 2. 构建客户端（会把 netease-sdk.dex 合成 classesN.dex 并重新签名）
cd client && ./build-with-sdk.sh assembleDebug

# 3. 装机
adb -s <serial> install -r build/sdk-out/app-debug-sdk.apk
adb -s <serial> logcat -c
adb -s <serial> shell am start -n <pkg>/com.campusrun.client.MainActivity
adb -s <serial> logcat -d | grep NeteaseCipher
# I NeteaseCipher: whitebox ready=true
```

没有许可证文件时 `whitebox ready=false`，请求不带 `headerSign`，UI 不会假装成功。

## 仍未确认

- ~~服务端是否接受我们这份 `headerSign`~~ **已确认（2026-10-30 真机 live）**：客户端自己生成的 `headerSign`
  被网关接受，`login` / `user/info` / `student/get/class` / `recordssummary` 全部 200/10000
  （`analysis/findings/2026-10-30-client-live-e2e.md` §3）。缺签名时网关回 200 + 空体，这条对照也成立。
- 官方 `headerSign` 的 `tokenSign` salt 由 native `getSecretKey(5)` 派生，
  当前用的是 `res/values/strings.xml:md5_sign_salt` 的 fallback
  `&wh2016_swcampus`。
- 跑步记录上传的服务端校验规则（蓝牙/步频/轨迹一致性），未做任何伪造。
