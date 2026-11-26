---
name: reverse-scope
description: 逆向分工与过程产物/结果边界：apk/ 整目录 gitignore，分析对象元数据钉在本篇
updated: 2026-11-26
---

# 逆向归仓库主，`apk/` 不随仓库走

**逆向分析是仓库主的工作，贡献者不参与**，只读结果。仓库不保留分析对象的落脚点：`apk/` 整目录 gitignore（入库的 `.gitkeep` 已删），根目录的 `SHA256SUMS`、`fetch-apk.sh`、`manifest.json` 已删。需要复现某个证据时自己取 APK（官方渠道或自己设备上的 base.apk）、显式传路径给工具（`./tools/unpack.sh /path/to/base.apk`），不要在仓库里重建 `apk/` 落脚点。

**过程产物 vs 结果的边界**（决定一个文件进不进仓库）：

- **过程产物**：分析对象与逆向现场——APK、根目录元数据、脱壳 dump、抓包、机器生成的中间输出（recon 的 badging / manifest 树 / zip 清单、strings 字符串表、native reports 与分析脚本）。只在本地（`apk/` 与 `.gitignore` 钉住的目录），不进仓库；2026-11-26 起 `analysis/recon/`、`analysis/strings/`、`analysis/native/reports/`、`analysis/native/work/` 已从仓库删除并钉住——结论在 knowledge，产物用 `tools/scan.sh` / `tools/unpack.sh` 随时重新生成。
- **结果**：有人重读的结论——`.agents/knowledge/` 条目、端点 catalog、`analysis/api/live-probe-results.json`（真机 16 case 汇总）。照常入库，是贡献者与仓库主共享的全部。
- 拿不准就放 `apk/` 或既有忽略目录，在 knowledge 对应条目里引用它即可。`analysis/` 里入库的只剩 `api/` 的三个 JSON（catalog、relations、live-probe-results）；探针原文目录（`probe-out/`、`probe-specs/`）2026-11-26 起也不入库（批次实验设计在 [[api-endpoint-contracts]]「探针批次地图」），其余目录（`dump/`、`jadx-*`、`native/lib`、`recon/`、`strings/`、`device-logs/`）都是过程产物，gitignore 或本地重建——按这个判据走，不要把整目录当成一类。

**历史证据的口径**：逆向过程曾产出过一批按日归档的证据记录（findings，2026-10-29 到 2026-11-18），已于 2026-11-26 整体删除——现行结论全部并入 knowledge 各条目，历史原文随 git 历史可考。不要再新建 findings/ 目录。

**分析对象元数据**（核对自取的 APK 与当初分析的是否同一份）：

- **7.3.93**（versionCode 407，主分析对象，大小 330,321,806 B，`minSdk 26` / `targetSdk 33`，加固壳 netease nis，签名 `CN=zjwh`，证书 SHA-256 `5c385520404ed86dd8aa6adf6c7b954662a5cb221ef79f3757a6b4c8003f101f`）：APK SHA-256 `1eefb0bd81adb5af29ef701fd8f3daf53b926b76f4b2a057e62e195ba873b3c7`
- **7.4.01**（versionCode 409，交叉复核 + unidbg 对照）：APK SHA-256 `59d8fd591516901cd2f5c312e10bcddb6fc22e253d8aa98bb0d1e67a3c7bde61`

**注意**：仓库里另有 `client/app/src/main/jniLibs/SHA256SUMS`（core `.so` 产物契约，见 [[core-artifact-contract]]），与本条无关，不要删。`tools/unpack.sh` / `tools/scan.sh` 的 `APK=${1:-apk/base.apk}` 默认值故意保留——显式传参不受影响。
