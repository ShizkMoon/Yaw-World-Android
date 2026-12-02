---
name: repo-collaboration
description: 协作流程事实：无 CI 绿了靠本地、上游会 force-push 且 merge 后要逐条核对索引、squash 合入、daemon 内存治理
updated: 2026-12-02
---

# 协作与环境事实

## 仓库没有 push CI

没有分支保护、没有 push 触发的 CI：`.github/workflows/release.yml` 只在打 `v*` tag 或手动 `workflow_dispatch` 时跑。「测试绿了」只能靠本地实跑，不能等 CI 兜底。没有写权限的 fork 已不需要（owner 授权直接 push），也不要再建。

## 上游会 force-push，merge 后必须逐条核对

上游持续前进并**重写历史**（2026-11-23 一天内出现过 79 commits 的 force update）。每次 push 前先 fetch 比对；需要改写已推送历史只能 `--force-with-lease=main:<远端当前SHA>`（显式钉期望值，否则别的客户端刚 fetch 过时失去保护）。

**比「落后了没有」更容易漏的一步**：上游整段重写过同一个文件（`AGENTS.md`、索引 README 最容易中招）时，merge 会按上游版本落地那一段，本地新增的**条目**静默消失——文件在、`git status` 干净、`git log` 也看不出丢了什么。2026-11-24 真实发生过：本地给 memory README 加的两行索引在上游重排整张索引表时被覆盖。

merge 上游之后、push 之前，对每个「两边都动过」的文件核对本地条目还在不在；索引 / 清单类文件额外做一次「每个 .md 文件是否都有索引行」的全量比对。**判据：一个 .md 文件如果没有任何索引行或链接指向它，就等于不存在。**

## 合入上游用 squash

一批相关提交最终在历史里**只有一条**（指提交粒度，不是 push 次数）：`git switch -c <branch> origin/main` 后 `git merge --squash <旧tip>`。冲突的默认解是**保留上游（owner）的版本号**——APP 版本号只有 owner 能改（协开发不升版本，见 ywa AGENTS §1.1），squash 时曾解成「保留我们的 0.6.0」被 owner 纠正。

## 构建 daemon 的内存治理（demoliisher 的机器，32GB）

Gradle 与 Kotlin 构建守护进程空闲时也常驻内存（实测各 ~1.4GB / ~1.9GB，堆上限 `-Xmx3g`）。只有 客户端工程会触发它们；core 的 cargo 构建不产生 daemon（验证 CLI 已退役）。daemon 空闲 3h（Gradle）/ 2h（Kotlin）自灭，但自灭前一直占内存。

**判断标准只有一条：接下来还会不会构建客户端。** 连续迭代客户端时留着；转去做别的、开模拟器或 Studio 前内存紧、收工时清掉。杀错的代价几乎为零（下次构建自动重建，只慢 10–60s），拿不准就清。

操作（JDK 要显式设 `JAVA_HOME`）：`gradle.bat --status` 只读探测安全；`--stop` 只杀匹配版本的 daemon；Kotlin daemon 按 PID 杀（命令行含 `KotlinCompileDaemon` 的 java 进程）。VS Code 的 Java 扩展包会拉起自己的一整套 Gradle daemon，**不要装回来**。

## Markdown 一律不折行

GFM 等渲染器在折行处补一个空格：英文是词边界无害，中文没有词间空格，那个空格就是凭空多出来的视觉污染。源码不折行是唯一与渲染器无关的写法。自查用本仓库 `.agents/skills/markdown-reflow/` 的 `scan.py`（必须 `files_with_wrap=0`）。

改写器与检查器**必须共享同一份「结构」定义**，否则检查器会报出改写器永远不会处理的告警（实测：YAML frontmatter 的 `description:` 是一行长文本，扫描器不认就会永远误报）。其他硬约束：接缝留不留空格看行内标记里的实字符（`` `x.kt` ``+中文留空格、`**粗**`+`。`不留）；CRLF/LF 原样还回去；验收忽略空白比对 + 标记计数两组并用，但接缝空格要人工看渲染结果确认。
