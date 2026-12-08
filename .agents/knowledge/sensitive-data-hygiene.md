---
name: sensitive-data-hygiene
description: 敏感数据卫生：真实围栏坐标+点名是位置指纹、凭据文件不进仓库、错误文案不吃响应体、提交前看 git status
updated: 2026-12-08
---

# 敏感数据卫生

## 「位置指纹」判据

真实围栏坐标 + 真实打卡点名的组合就是「这是哪所学校」的位置指纹，两者单独出现都不行。`zone.json` 这类文件（围栏坐标 + 打卡点名）泄露的是学校身份，清理时一起删。

## 凭据文件不进仓库

`tools/.pair.json`、`tools/.fp*.out|err` 这类解出来的文件里有真实 `uid` / `token` / `tokenSign` / `deviceName` / 完整信封。历史 findings 的正文做过打码（已删），但**旁边的一次性输出文件容易漏**——清理时不能只查「看起来像报告」的文件。

## 用户可见文案不吃错误响应体

错误文案只带 HTTP 状态码：响应体可能回显账号字段，而文案会被 UI 直接渲染。

## 客户端运行时日志自带脱敏

`WireLog`（`data/api/WireLog.kt`，记录 core 调用的出入；网络本体在 Rust core，Kotlin 侧已无 HTTP 拦截器）的口径：响应体与 `data` **永不打印**（只打长度 + 信封 `error`/`message` 截 60 字）、端点只打参数名不打值、业务失败的请求侧只打白名单数字/标志摘要（`REQUEST_WHITELIST`，不含 uuid/uid/坐标/token）；`SensitiveLog.redactJson` 的键清单含 `name/teacherName/studentName/className/telephone/psign/alias`。写联调脚本时沿用这套口径，不要把响应体贴进日志或导出。

## 提交前看 `git status`，按路径 add

工作区常驻一批未跟踪文件（本地分析数据、release 已摘掉的资产与 `.so`），`git add -A` 会把它们一起带进去。`.gitignore` 是防「顺手 add」，不是防「有意 add」——提交前一定看 `git status`，按路径 add。

## 环境记忆必须标 GitHub 账户名

写任何「本机怎么怎么样」的记忆、表格、结论时带上 GitHub 账户名。不标的话，两台机器互不相同的真实实测值会被读成「同一台机器换过配置」（「旧设备」「过期信息」），仍然有效的那套被删掉——两个结论都对，混在一起就都错。判断依据是 git 提交者 / `gh api user`，不是猜。表格混装多台机器时加一列账号；引用别人的实测值写「据 `ShizkMoon` 的记录」，不写「本机」。
