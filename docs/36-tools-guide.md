# `tools/` 工具箱导航

`tools/` 看着乱，不是因为文件多，而是因为三类性质完全不同的东西堆在同一个目录里：有代码在依赖的现行工具、只在手工复现逆向过程时用的现场工具、以及服务对象已被删除或所属方向退出交付范围的归档。文件名看不出区别——`campus-roads.py` 看起来是个正常的数据生成脚本，实际它的输出目标已在 2026-11-25 随底图一起删除；`frida/` 看起来像运行时工具，实际去广告早已退出交付范围。这份文档按「有没有活着的消费方」重新分组，给出每个工具的现状与调用关系。它是导航，不重复各工具的具体用法。

## 0. 判据：有没有活着的消费方

后续 agent 拿不准某个工具能不能用时，先归到正确的档，再看它：

| 档 | 定义 | 能不能当现行方案 |
| --- | --- | --- |
| 现行 | 有代码、测试、构建脚本或 runner 流程实际调用 | 能，但看清边界（如 `make-license.sh` 只用于对照实验） |
| 现场工具 | 手工复现逆向过程时用，无自动调用方，但对象和产出仍有效 | 能，用于证据复现，不进交付链路 |
| 归档 / 废弃 | 服务对象已删除，或所属方向退出交付范围 | 不能，文档或脚本里提到它时按历史处理 |

关键一句：**别按目录名或文件名判断，按「谁在调用它、它的产出给谁用」判断。** 判断依据是 `git log`（最后一次改动）、代码里的实际引用、以及 `docs/archive/` 是否收了它的说明。

## 1. 现行工具（可放心用，注意边界）

### 1.1 逆向 recon 的入口

贡献者不参与逆向分析，只读它的结果（`AGENTS.md` §1.5）；这四个脚本是「自己取 APK、显式传路径」时的现场入口：

| 脚本 | 做什么 | 产出 / 调用方 |
| --- | --- | --- |
| `tools/env-check.sh` | 用 `command -v` 检查 jadx / apktool / aapt2 / adb / frida 等，在 `$ANDROID_HOME/build-tools` 下找最新的 apksigner / zipalign | 无入参，缺任一即退出 1；`README.md` 流程第一步。刻意不检查 `apk/base.apk`（仓库已无此落点） |
| `tools/unpack.sh <apk> [out]` | `aapt2 dump badging/xmltree` → `unzip -l` → `apktool d` → `jadx` → 解 arm64 so 并 `strings` | `recon/ strings/ libs/ apktool/ jadx/`；smali 少于 100 时提示「业务 dex 被加固」并指向 `docs/01` |
| `tools/scan.sh <apk> [out]` | 从 APK 取 `classes.dex`，扫 SDK 前缀、端点、host、类描述符、广告类、配置串 | 8 份摘要表；`docs/01` 的类描述符计数来自它；部分步骤依赖 `unpack.sh` 先产出 `manifest.xmltree` |
| `tools/verify.sh <apk>` | SHA-256、badging 关键行、apksigner 证书与 `verify -v`、数 smali 判加固 | 手工核验，无自动调用方 |

`scan.sh` 里的广告类扫描是历史广告清单分析的遗留，但脚本本体仍是现行 recon 工具，不要因此整份否定它。

### 1.2 runner 的运行时依赖

| 工具 | 角色 | 调用关系 |
| --- | --- | --- |
| `tools/unidbg/src/SignService.java` | 常驻签名服务：同 JVM 内被调用的制作信封、签名、解密入口；也可 stdio 行式 JSON 独立运行 | `runner/run.sh` 先 `javac tools/unidbg/src/*.java` 再编 runner；`UnidbgSigner.java` 反射调用它；见 §3.1 |
| `tools/geetest/solve.sh` + `solve.mjs` | GeeTest v4 滑块自动完成：本地 http 喂官方 gt4 页面，页面内算缺口，CDP 真鼠标拖动 | `runner login` 留 attempt → `solve.sh` → 写 `runner/state/geetest-result.json` → `runner login --gee <file>`；见 `docs/30` §0、`docs/18` §11 |

这两个是 runner 流程里真正被依赖的工具。`unidbg/` 目录下的其他 Java 文件多为分析探针（见 §3.2），不要误以为它们都在运行链路里。

### 1.3 core 的测试契约

`tools/kdf-vectors.txt` 是 100 行 KDF 测试向量（四组 keyData → 例程 `0x3b4b8` 的 16 字节 AES key），由 `tools/unidbg/src/KdfTrace.java` 录制。`core/src/crypto.rs` 的 `derive_response_key_replays_recorded_vectors` 在 `cargo test` 时直接读它（`CARGO_MANIFEST_DIR/../tools/kdf-vectors.txt`），是 Rust 响应 KDF 的回归契约。**改动 KDF 时要连带看这个文件，不要当成普通数据文本。**

### 1.4 对照实验工具

`tools/make-license.sh` 把官方 APK 裁成约 0.7 MB 的授权宿主 APK，调用 `tools/apksig-embed/make_license_apk.py` 保留原始签名块与 `assets/pic_error_78219.png`，默认输出到 `client/app/src/main/assets/license.apk`。用途是给装有官方白盒 SDK 的 debug 包做**设备侧对照实验**；release 包不带 SDK，客户端加解密只有 core 一份，它不参与 Live 构建（`client/README.md` 明确写了这条边界）。`apksig-embed/` 其余五个脚本是同一次授权锚点攻关的历史实验，见 §4。

### 1.5 证据复现工具

这些没有自动调用方，但对象与产出仍有效，用来重读既有 finding 的证据：

- `tools/verify-dump.py <outdir> <seg.bin>...`：识别 `dex\n` 与被壳抹成 `038\0` 的两种头，补回魔数、校验 `file_size` / 端序 / adler32 / sha256，报告业务 marker。与 `scan-anon.sh` 配套，见 `analysis/findings/2026-11-17-windows-dump.md`。
- `tools/verify-k-wrap.py`：复算信封 `k = pow(00 02‖PS‖00‖key, 65537, N)`，逐条比对 `NetsecKRand` 日志，`--selftest` 自检模数。见 `analysis/findings/2026-11-18-netseckit-k-field.md`。
- `tools/scan-anon.sh`：设备上执行（`#!/system/bin/sh`），列出进程每个匿名 rw-p 段首页前 16 字节，定位脱壳 dex 所在的内存段。

## 2. 现场工具（手工复现逆向过程，非交付链路）

贡献者不参与逆向分析，这些只在仓库主或需要复现证据时手工用，不要把它们写进交付链路：

| 工具 | 做什么 | 备注 |
| --- | --- | --- |
| `tools/memdump/main.go` | 第二代内存 carver：识别被抹魔数的 `038\0` 并补 `dex\n`，尺寸门槛、多串命中、FNV 去重、跳过 `base.apk` 映射段 | **复现脱壳用它，不用 `dexdump`**；产出过 `business-entity.dex` |
| `tools/dexdump/scanner.go` | 第一代 carver：按 `dex\n` / `cdex` 魔数扫 `/proc/<pid>/maps`，校验 adler32 | 功能被 memdump 覆盖，保留只是历史；`//go:build linux` |
| `tools/dexparse/dexparse.py` | 无 SDK 依赖的 DEX 头 / class_def 读取器，兼容 `038\0`；`distinct.py` 按 SHA-1 去重一批 carve 文件 | 用于 entity recovery 与 teacher binding 的 finding |
| `tools/dump-dex.sh` | `frida-dexdump -f` 抓目标进程 dex 到 `analysis/dump` | 依赖设备上的 frida 环境 |

这些工具的操作对象是本地的脱壳现场产物，不进仓库；判断标准见 `AGENTS.md` §1.5「过程产物 vs 结果」。

## 3. `tools/unidbg/`：现行签名依赖 + 分析探针混合体

`tools/unidbg/` 是贾维斯式的复杂目录，单独说明。它**不是编译期依赖**（`docs/28` §架构明确 client / core 与它无编译关系），但在两处是活着的：runner 的签名后端、官方 so 的验证基准。目录里 `lib/`（16 个 maven jar）、`logs/`、`tmp/`、`apache-maven-3.9.9/`、`maven.zip` 都被忽略，工作区里残留的是本地现场；源码、`pom.xml`、`run.sh`、`README.md` 才入库。

### 3.1 为什么是 Java，以及 SignService 为什么常驻

两层原因，别混为一谈：

1. **unidbg 框架本身是 Java**（`pom.xml` 钉 `com.github.zhkl0228:unidbg-android:0.9.9`）。它的作用是在 JVM 里模拟 arm64 指令与 JNI 环境把官方 `.so` 跑起来——这个生态天然是 JVM 生态，harness 没有别的选择。
2. **runner 需要在同一个 JVM 里调它**。`docs/30` §0 写得很直白：这台机器没有 kotlinc / Gradle，只有 JDK 21；而 runner 要复用那 14 个不值得逐字节重写的 native 白盒 cipher。于是 `SignService` 做成常驻：首次 `ensure()` 付模拟器启动成本（建 64 位 AndroidEmulator、映射约 330 MB 官方 APK 供 SDK 找授权锚点、加载 `libswsport.so` 与 `libnetseckit-4.2.4.so`），之后静态复用，每次只剩一次 JNI 往返；每签一次都重载既有分钟级开销又会因缺授权 APK 失败。

`SignService` 有双入口：静态方法 `secretKey/headerSign/tokenSign/responseKey/decrypt/salt` 供同 JVM 调用；`main()` 是行式 stdio 服务（首行 `{"ok":true,"op":"ready","saltLen":33}`，之后一行 JSON 进一行 JSON 出），unidbg 日志改道文件以免污染 JSON 流。runner 默认走 `hybrid`（`HybridSigner` 同时持有 `RustSigner` 与 `UnidbgSigner`），unidbg 后端用于对照验证——Rust 结果有疑问时切 `-Drunner.signer=unidbg`。

### 3.2 Java 文件按功能分组

| 组 | 文件 | 作用 |
| --- | --- | --- |
| JNI stub / 模拟器基础 | `NetsecJni.java`、`NetsecEmu.java`、`SwsportEmu.java`、`DeviceProfile.java` | `NetsecJni` 是满足库内 JNI 调用的 `AbstractJni`；`NetsecEmu` 加载 so、映射 guest base.apk、封装 encrypt/decrypt；`SwsportEmu` 调 `getSecretKey(i)`；`DeviceProfile` 是固定 20 字段设备画像 |
| 签名服务 | `SignService.java` | 常驻签名入口，runner 依赖，见 §3.1 |
| 白盒加密 / 信封分析 | `NetsecDecrypt*.java`、`NetsecEncryptKey.java`、`NetsecKeyTrace.java`、`NetsecTableDump.java`、`DiffDriver.java` | 响应通道解密、四种解密假设实验、离线 dump 解密、key/IV 与 cipher 初始化抓取、逐块 key schedule、S 盒 / T 表 dump、与 Rust 链逐段差分 |
| KDF 分析 | `KdfProbe.java`、`KdfTrace.java`、`NetsecKdfCall.java`、`NetsecKeyDerive.java`、`NetsecRespKey.java` | 围绕 `0x3b4b8` 的探针 / 逐 case trace / 黑盒调用 / 压缩假设验证；`kdf-vectors.txt` 由 `KdfTrace` 录制 |
| RSA `k` 字段 | `NetsecKWrap.java`、`NetsecKTrace.java`、`NetsecKRand.java` + `extract-rsa.py` / `dump-rsa-der.py` | 定位 RSA 公钥消费、在 guest 内存搜 128 字节 `k`、用固定随机流把 padding 变成可验算的量（对应 `verify-k-wrap.py`） |
| GeeTest 原生 | `DeepknowEmu.java` | 模拟 `libdeepknow-lib.so` 的 `JNI_OnLoad`，调 `getExtraData` / `getPostParamForDeepknow` |
| 诊断 | `Dis.java`、`GotDiag.java`、`JniProbe.java` + 若干 py | 迷你 AArch64 反汇编、GOT dump、任意 so 的 JNI 注册面探测；Python 侧做信封离线解密、候选 key/IV 扫描、官包 vs Rust 差分、Rust 信封校验 |

`run.sh` 是总驱动（`build` + `swsport` / `netsec*` / `deepknow` 等子命令）。它里面的 JDK 路径与 `apk/base.apk` 是机器相关的本地路径，换机器要自己改；分析对象不随仓库走，见 `AGENTS.md` §1.5。

## 4. 归档 / 废弃（不可当现行方案）

这一节是防止后续 agent 踩坑的重点。看到这些工具出现在旧文档里，按历史处理，**不要照着恢复或重新启用**。

| 工具 | 为什么废弃 | 现行替代 |
| --- | --- | --- |
| `tools/osm/campus-roads.py` | 输出目标 `client/app/src/main/assets/campus-roads.json` 已在 2026-11-25 随底图整体删除（`0e5ebf8` 删了 38 个文件却没动这个脚本，成了「代码还在、服务对象没了」）；Overpass 语料与 `core/src/source/overpass.rs` 也一并删除 | 换学校走 `campus-nav` 仓库发布的 `assets/school-roads.json` + jsDelivr GeoJSON，见 `docs/33` |
| `tools/frida/*` | 四个 JS 全服务于去广告攻关，去广告已退出交付范围（`docs/06` §去广告）；最后改动 2026-10-30 | 无，仅归档 |
| `tools/build-patched.sh` | 脚本自己就警告「业务 dex 被加密，重打包不会解密，可能触发签名校验」；`docs/archive/05` 定性「只是保留流程，不是可用补丁」 | 无 |
| `tools/qemu-boot-attempt.sh` | 一次脱壳环境攻关实验，非现行链路 | 见 `docs/archive/10` |
| `tools/apksig-embed/` 其余五个 | `drop_asset_slice.py`、`build_license.py`、`filter_apk.py`、`pad_apk.py`、`embed_sigblock.py` 来自授权锚点二分攻关，无现行调用方 | 只有 `make_license_apk.py` 现行，见 §1.4 |
| `tools/secprobe/` | 非 root 真机对照实验，私有素材已被 gitignore，仓库里没有可运行素材；最后改动 2026-10-30 | 官方 so 的现行位置是 `tools/unidbg` 与 runner 的 unidbg / hybrid 后端 |
| `tools/ndkfix/` | Waydroid / libndk 脱壳攻关遗留的 `LD_PRELOAD` shim，无引用与调用方 | 无 |
| `tools/geetest/` 的 `proto_cv*.mjs`、`cv_exp.mjs`、`probe*.mjs`、`dom_dump.mjs`、`png.mjs`、`crop.mjs` | 缺口定位算法的原型与 DOM 探测，`solve.mjs` 不引用它们；硬编码了别人机器上的 playwright 路径 | 只有 `solve.sh` + `solve.mjs` 现行，见 §1.2 |
| `tools/RsaBlock.java`、`tools/TryDec.java` | 两个 Java 文件之前的一次性实验片段，全仓无引用 | 对应能力已由 `verify-k-wrap.py` / `kdf-vectors.txt` 体系覆盖 |

注意 `tools/env-check.sh` 仍检查 `frida` 只是环境清单遗留，不代表 frida 脚本在交付链路里。

## 5. 调用链速查

```text
runner 构建：runner/run.sh → javac tools/unidbg/src/*.java → javac runner/src
runner 签名：RunnerMain → HybridSigner(RustSigner | UnidbgSigner) → SignService（同 JVM 反射调用）
runner 登录：login(exit 2 留 attempt) → tools/geetest/solve.sh → solve.mjs → geetest-result.json → login --gee
core 测试：derive_response_key_replays_recorded_vectors → tools/kdf-vectors.txt
对照实验：tools/make-license.sh → apksig-embed/make_license_apk.py → client/app/src/main/assets/license.apk
证据复现：scan-anon.sh（dump 段）→ verify-dump.py（修 dex）；NetsecKRand 日志 → verify-k-wrap.py
```

## 6. 维护约定

新增或删除工具后同步更新本表与技能 `.agents/skills/tools-guide/`：工具的性质（现行 / 现场 / 归档）会随架构迁移变化，例如底图删除就让 `campus-roads.py` 从「现行」掉到「废弃」。`docs/` 与 `README.md` 里出现某个工具时，先看这里确认它还活着，再照着写流程。
