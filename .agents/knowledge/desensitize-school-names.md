---
name: desensitize-school-names
description: 真实校名/校区名不进仓库（含拼音缩写与文件名）；摘要单向不可逆；测试用合成校名
updated: 2026-12-10
---

# 真实校名、校区必须脱敏

**提交到仓库的文本里不能出现真实学校名或校区名**，包括拼音缩写和拼音文件名。

- 清单里只留 SHA-256 摘要（`SchoolKey.digestOf()`），单向不可逆。
- 测试用合成校名（`Demo University Main Campus`）钉归一化规则。
- fixture 文件名用中性名（如 `published-campus.map.json` 这样的形状——该文件本体已删，命名约定仍有效）。
- `AGENTS.md` 自己也不能写真实校名：自查命令不把校名抄成模式，改用 CJK 字符区间加文件清单人工确认。
- 用户可见的错误文案只带 HTTP 状态码、不吃错误响应体：响应体可能回显账号字段，而文案会被 UI 直接渲染。
- **mod 数据文件同样不带校名（2026-12-10 用户口径）**：mods 仓库的 mod 文件删掉了 `meta.school`，文件名哈希前缀（会话校名原文的 SHA-256 前 7 位）是唯一的名字→文件绑定；围栏名、overlay 标签、上传 `geoFencesJson` 的 `name` 都由客户端从会话传入，值不变、来源不在文件。git 历史里 2026-12-10 之前的提交仍含校名（GitHub 代码搜索只索引默认分支，翻历史需要刻意动作）。

**为什么**：不是保密要求，是「别人的学校不该由我们替它出现在仓库里」。曾发现资产里 107 个 OSM 名称（含校名、图书馆、正门、路名）这样的漏网；2026-11-25 底图整体删除后，底图资产、OSM 语料与拼音标识符遗留已一并清掉。现存约束只剩测试合成校名与文档自查。

## 自查命令

```bash
# 学校相关代码与测试：允许界面提示语（中文），不允许校名/校区名/拼音缩写
git grep -n -P '[\x{4e00}-\x{9fff}]' -- \
  'app/src/main/java/gh/shizkmoon/yawworld/data/schoolroads/SchoolRoads*' \
  'app/src/test/java/gh/shizkmoon/yawworld/data/schoolroads/SchoolRoads*'
git ls-files | grep -iE 'guangyao|zhongshan'   # 期望：只剩上游历史遗留
```
