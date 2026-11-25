---
name: reverse-eng-not-a-contributor-job
description: 分析对象 APK 不随仓库走：apk/ 整目录 gitignore，逆向流程归仓库主，贡献者只读 analysis/ 与 docs/ 的结论
metadata:
  type: project
created: 2026-11-25
reviewed: 2026-11-25
---

2026-11-25 拍板：**逆向分析是仓库主的工作，贡献者不参与**。仓库不再保留分析对象的落脚点——`apk/` 整目录 gitignore（连同入库的 `.gitkeep` 一起删除），根目录的 `SHA256SUMS`、`fetch-apk.sh` 与 `manifest.json`（分析对象元数据：版本、哈希、签名证书、加固壳）删除。**逆向过程产物只允许出现在本地（`apk/` 与 `.gitignore` 钉住的目录）里**，不进仓库根目录；仓库里留的只有**结果**：`docs/`、`analysis/findings/`、端点 catalog、recon 摘要这些有人重读的结论。贡献者只读结果，需要复现某个证据时自己取 APK、在自己的环境里跑，不经过仓库内的固定路径。

分析对象的元数据钉在这里（原根 `SHA256SUMS` 与 `manifest.json` 的内容，撤掉文件后唯一保留处）：

- **7.3.93**（versionCode 407，主分析对象，大小 330,321,806 B，`minSdk 26` / `targetSdk 33`，加固壳 netease nis，签名 `CN=zjwh`，证书 SHA-256 `5c385520404ed86dd8aa6adf6c7b954662a5cb221ef79f3757a6b4c8003f101f`）：APK SHA-256 `1eefb0bd81adb5af29ef701fd8f3daf53b926b76f4b2a057e62e195ba873b3c7`
- **7.4.01**（versionCode 409，交叉复核 + unidbg 对照）：APK SHA-256 `59d8fd591516901cd2f5c312e10bcddb6fc22e253d8aa98bb0d1e67a3c7bde61`

**为什么**：

1. `apk/` 里入库的内容从来只有 `.gitkeep`（330 MB 的 APK 本体被 gitignore），它对仓库没有信息量，只是占一个根目录位置。
2. 贡献者（demoliisher 机器上）的 `apk/` 里连 `base.apk` 都没有——这个流程本来就只有仓库主在用。
3. 根目录整洁是用户（贡献者）明确要的：README 第 41 行的「放到 `apk/base.apk`」流程对贡献者是不可达的，留着反而误导。
4. 根 `manifest.json`（`38237eb`，2026-10-29 bootstrap 时提交）没有任何代码或脚本消费它，2026-11-17 的 finding 里已记过它内容过期（写着 7.3.93，而 `apk/base.apk` 当时已换成 7.4.01）——一份会过期、无人读的元数据文件，按「逆向产物不进根目录」的规矩一并删除。

**被否掉的替代**：保留 `SHA256SUMS` / `fetch-apk.sh` 让逆向流程对任何人都可复现。否掉的理由是分工边界——可复现性由「docs/findings 里的方法 + 自己取 APK」保证，不靠仓库内脚本；`tools/unpack.sh` 与 `tools/scan.sh` 仍接受显式路径参数，能力没删，只删了默认落点。`tools/env-check.sh` 里「`apk/base.apk` 不存在」的 WARN 一并删除（目录都不存在了，WARN 恒触发）。

**注意**：仓库里另有 `client/app/src/main/jniLibs/SHA256SUMS`（core `.so` 产物契约，见 [[core-artifact-contract]]），与本条无关，不要删。`tools/unpack.sh` / `tools/scan.sh` 第 6 行的 `APK=${1:-apk/base.apk}` 默认值故意保留——显式传参时不受影响，历史 findings 里的命令示例也照旧可读。`.gitignore` 的 `apk/` 行带注释「逆向过程产物只允许出现在 apk/ 里」。过程产物 vs 结果的边界：**结果 = 有人重读的结论**（`docs/`、findings、catalog、recon 摘要，入库），**过程产物 = 某次分析的现场**（APK、元数据、dump、抓包，只在本地）；拿不准就放 `apk/` 或既有忽略目录。注意 `analysis/` 里两类都有：`findings/`、`recon/`、`api/`、`strings/` 的计数是结果（入库），`dump/`、`jadx-*`、`native/lib`、`device-logs/` 是过程产物（已 gitignore）——删除或新增时按这个判据走，不要把整目录当成一类。

行为规则提炼在 `AGENTS.md` §1.5（「逆向归仓库主，`apk/` 不随仓库走」）。
