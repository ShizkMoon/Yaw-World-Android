---
name: tools-guide
description: 判断仓库 tools/ 下某个工具能不能当现行方案用，以及在需要跑 unidbg 签名、GeeTest 滑块、recon 脱壳、证据复现时该用哪个脚本。Use when 读者面对 tools/ 下的脚本或文档/旧 finding 里提到的工具，拿不准它是否还有效、该不该照着做、是否被删除或退出范围（如 campus-roads.py、frida/*、secprobe、build-patched.sh），或需要定位 runner 的签名/滑块依赖、core 的 KDF 测试向量、脱壳证据复现工具。完整说明在本技能与 `.agents/knowledge/` 各条目。
---

# `tools/` 工具箱导航

`tools/` 把三类性质不同的东西堆在一起：有代码依赖的现行工具、手工复现逆向的现场工具、服务对象已删除或方向已退出范围的归档。**光看文件名分不出来**——`campus-roads.py` 看起来正常，产出目标已随底图删除；`frida/` 看起来是运行时工具，去广告早已退出范围。完整分组与调用链见本技能速查表，定性依据见 `.agents/knowledge/` 对应条目（[[deleted-things]]、[[out-of-scope]]）。

## 核心判断：按消费方，不按文件名

拿到一个工具先归到三档之一（判据见下）：

1. **现行**——有代码/测试/构建脚本/runner 流程实际调用。能用，但看清边界（`make-license.sh` 只用于对照实验，不进 Live 构建）。
2. **现场工具**——手工复现逆向时用，无自动调用方，但对象和产出仍有效。能用于证据复现，不进交付链路。
3. **归档/废弃**——服务对象已删或方向退出范围。**不能用**，旧文档/旧 finding 提到它时按历史处理，不要照着恢复。

判断依据：`git log`（最后一次改动）、代码里的真实引用、`.agents/knowledge/` 是否收了它的定性。别凭目录名猜。

## 高频速查

### 现行，可放心用

| 需求 | 用哪个 |
| --- | --- |
| 环境体检 | `tools/env-check.sh`（无入参；刻意不查 `apk/base.apk`） |
| 取 APK 做 recon | `tools/unpack.sh <apk> [out]`、`tools/scan.sh <apk> [out]`；核验用 `tools/verify.sh <apk>`。贡献者只读结果，不参与逆向分析（`AGENTS.md` §1.5），显式传 APK 路径，不在仓库里重建 `apk/` 落点 |
| runner 签名 | `tools/unidbg/src/SignService.java`：`runner/run.sh` 先 javac 它再编 runner；`UnidbgSigner` 同 JVM 反射调用。为什么常驻、为什么 Java：见 `.agents/knowledge/unidbg-and-sign.md` |
| runner 过滑块 | `tools/geetest/solve.sh` + `solve.mjs`：`login`(exit 2) → solve → `login --gee <file>`；见 `.agents/knowledge/runner-e2e.md` 与 `geetest-automation.md` |
| core KDF 测试 | `tools/kdf-vectors.txt` 是 `core/src/crypto.rs` 的回归契约，**改 KDF 别当普通文本动** |
| 对照实验（设备侧） | `tools/make-license.sh` → `apksig-embed/make_license_apk.py`，产出 license.apk；仅 debug 包对照，不进 Live 构建 |
| 证据复现 | `verify-dump.py`（修 dex）、`verify-k-wrap.py`（验信封 k）、`scan-anon.sh`（列内存匿名段） |

### 现场工具，手工复现脱壳用

复现脱壳**用 `tools/memdump/main.go`，不用 `dexdump/scanner.go`**（后者被前者覆盖，保留只是历史）。`dexparse/` 读 DEX 头与 class_def，`dump-dex.sh` 是 frida-dexdump 包装。产出是本地过程产物，不进仓库。

### 归档 / 废弃，不可当现行方案（踩坑点）

| 工具 | 现状 | 现行替代 |
| --- | --- | --- |
| `tools/osm/campus-roads.py` | 产出 `campus-roads.json` 已随底图 2026-11-25 删除；「重新生成底图」已无对象 | `campus-nav` 清单 + jsDelivr GeoJSON（`.agents/knowledge/school-roads-manifest.md`）。**别恢复底图、Overpass 语料或 `source::overpass`** |
| `tools/frida/*` | 去广告退出交付范围（`.agents/knowledge/out-of-scope.md`） | 无，仅归档 |
| `tools/build-patched.sh` | 脚本自己就警告重打包不可用（早期去广告研究的结论） | 无 |
| `tools/qemu-boot-attempt.sh`、`tools/ndkfix/` | 脱壳环境攻关遗留 | 无 |
| `tools/apksig-embed/` 除 `make_license_apk.py` 外的五个 | 授权锚点二分攻关的历史实验 | 无 |
| `tools/secprobe/` | 私有素材被 gitignore，无可运行素材 | `tools/unidbg` + runner 的 unidbg/hybrid 后端 |
| `tools/geetest/` 的 `proto_cv*.mjs`、`cv_exp.mjs`、`probe*.mjs` 等 | 缺口算法原型，`solve.mjs` 不引用 | 只有 `solve.sh` + `solve.mjs` |
| 根目录 `RsaBlock.java`、`TryDec.java` | 一次性 Java 实验片段，全仓无引用 | `verify-k-wrap.py` / `kdf-vectors.txt` 体系 |

`tools/env-check.sh` 仍检查 frida 只是环境清单遗留，不代表 frida 脚本在交付链路里。

## 维护

新增/删除工具后同步更新本技能（tools/ 的导航现在只有这一处）。工具性质会随架构迁移改变——底图删除就让 `campus-roads.py` 从现行掉到废弃，这类变化要改表而不是追加变更日志。
