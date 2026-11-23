---
name: markdown-reflow
description: Remove hard line wrapping from Markdown so each Chinese paragraph is one line, without breaking code fences, tables, lists, links or inline code. Use when asked to 去折行 / 取消折行 / 不折行 / reflow Markdown, when a CJK doc has paragraphs broken mid-sentence at ~100 columns, or when checking whether a repo still violates the "一切 Markdown 内容避免折行" rule.
---

# Markdown 去折行

把「一句话被硬回车切成几行」的 Markdown 段落合回一行。规则出自 `AGENTS.md` §1.3「一切 Markdown 内容避免折行，尤其是中文文档」。

**为什么要做**：中文没有词间空格，一段话在 100 列处被硬回车切开之后，改一个词就得手工重排整段；diff 里一行改动会炸成三行；`grep` 一句完整的话永远搜不到。英文文档同样适用——一个句子一行比按列宽切开好读，也好 diff。

## 快速路径

```bash
cd <repo>
git ls-files '*.md' > /tmp/md.txt                    # 只处理入库文件，不碰 .gitignore 里的产物

# 1. 先看规模，别急着改
git ls-files '*.md' | python -I .agents/skills/markdown-reflow/scripts/scan.py

# 2. 备份原文件（脚本直接就地改写）
mkdir -p /tmp/orig && while read -r f; do mkdir -p "/tmp/orig/$(dirname "$f")"; cp "$f" "/tmp/orig/$f"; done < /tmp/md.txt

# 3. 改写
python -I .agents/skills/markdown-reflow/scripts/reflow.py $(cat /tmp/md.txt | tr '\n' ' ')

# 4. 两道校验，都必须 0 失败
while read -r f; do python -I .agents/skills/markdown-reflow/scripts/verify_structure.py "/tmp/orig/$f" "$f"; done < /tmp/md.txt
python -I .agents/skills/markdown-reflow/scripts/verify_content.py $(cat /tmp/md.txt | tr '\n' ' ')

# 5. 复扫，必须是 0
git ls-files '*.md' | python -I .agents/skills/markdown-reflow/scripts/scan.py
```

`python -I` 是必须的：它让解释器不把脚本所在目录和当前目录塞进 `sys.path`，否则仓库里任何一个 `json.py` 之类会被当模块导入。

## 难点与解决方式

以下是实际做完 188 个文件（约 3.8 万行、166 个被改写）时踩到的东西，按踩到的顺序排列。

### 1. 接缝该不该留空格——不是「中文就不留」

第一版规则是「接缝任一侧是 CJK 就不加空格」，看起来对，实际错。反例：

```markdown
转换只在 `data/map/GeoJsonFeatures.kt`
一处做，并有测试钉住。
```

合并成 `` `...kt`一处做 `` ——代码 span 和中文之间少了一个空格。反方向的错误是 `**粗**` + `。`：不加空格是对的，但同一行里 `**注意**` + ``code`` 之间又需要空格。

**解决**：先跳过行内标记符，再判断接缝两侧的「实字符」是否都是 CJK。

```python
LEFT_SKIP  = "*_`)]}>"     # 行尾的标记符不算内容
RIGHT_SKIP = "*_`([{<"     # 行首的标记符不算内容
# 只有两侧实字符都是 CJK 才无空格，其余一律一个空格
```

这样 `` `x.kt` `` + 中文 → 保留空格；`**粗**` + `。` → 不加空格；`` `a` `` + `` `b` `` → 一个空格（两个代码 span 之间本来就需要分隔）。

### 2. 哪些行根本不能碰

不能合并的东西比想象的多。漏掉任何一个都会破坏渲染：

| 类型 | 判据 | 处理 |
| --- | --- | --- |
| 围栏代码块 | ```` ``` ```` / `~~~` | 整块原样复制，**必须记住开启标记再匹配同一个标记关闭** |
| 表格 | 行首 `\|` | 一行一行保留，绝不合并 |
| 标题 | `^#{1,6}\s` | 独立成行 |
| 分隔线 | `---` / `***` | 独立成行；**注意它和 YAML frontmatter 的开头是同一个形状** |
| 链接定义 | `^\[[^\]]+\]:` | 独立成行 |
| 引用块 | `^>` | 见下一条 |
| 空行 | — | 永远是一段的结束 |

**围栏配对要认标记**：只判断「是不是 fence」而不判断「是不是同一个 fence」，遇到 ```` ```md ```` 里嵌 ```` ``` ```` 的例子会提前关闭，把后面的代码当正文合并掉。脚本里用 `tok = match.group(1)` 记住开头是反引号还是波浪号。

**frontmatter 与分隔线同形**：文件第一行是 `---` 时可能是 YAML 头。本仓库 188 个文件里没有 frontmatter，但脚本仍先做一次「第一行是 `---` 就整块复制到下一个 `---`」的处理，否则 YAML 会被当成正文合并成一行，直接毁掉文件。

### 3. 引用块：逐行合并，但只留一个 `>`

```markdown
> 长期记忆在 [`.agents/memory/`](.agents/memory/)，
> 索引见 [`.agents/memory/README.md`](.agents/memory/README.md)。**新事实先写进 memory。**
```

朴素做法是把 `>` 当结构行，于是每一行都独立保留，折行没去掉。正确做法是把整个连续 `>` 块的 payload 取出来合并，再只加一个 `>` 前缀。

**但 `>` 里可能嵌列表**：`> - 第一项`。合并 `>` 块时不能把内嵌列表项当成 payload 拼进上一项。本仓库实测 0 处，所以脚本目前直接合并——**如果以后出现，需要先判断 payload 是否以列表标记开头**。

### 4. 列表项：标记行 + 续行，缩进取标记自己的

```markdown
- **每次「生成」都是新路线**。两个生成器都拿计划自身数字做种子，
  同表单同钟点 → 同一条轨迹。
```

续行的缩进（这里是 2 个空格）**不是内容**，合并后要丢掉，只保留 `- ` 前缀。

**嵌套子列表不能被吞**：`  - 子项` 也匹配 `^\s*([-*+])\s`，如果只判断「以列表标记开头就停」，会把父项和子项正确分开——这是对的。但要注意父项续行与子项之间的边界：`^\s*([-*+]|\d+[.)])\s+` 这一条必须同时覆盖顶格和缩进的列表标记，否则子项会被拼进父项。本仓库有 316 行嵌套子项，靠这条规则全部保住。

**列表项后面紧跟的非空行是 lazy continuation**。按 CommonMark：

```markdown
- `app/src/test/java/...`
Do NOT touch `ui/**`.
```

`Do NOT touch` 那一行属于上面那个列表项。脚本会把它们合并成一行——**渲染结果完全一致**，这是正确行为，不是 bug。看到这种 diff 不要以为改坏了。

### 5. 硬换行（行尾两个空格）必须尊重

行尾两个空格在 Markdown 里是 `<br>`。合并时必须检查每个 piece 的 `endswith('  ')`，遇到就停止合并并保留。

本仓库实测 0 处，但这个判断留着——**它同时是「不要擅自吞掉用户有意的换行」的保险**。

### 6. 缩进代码块：先证明不存在，再动缩进

4 空格缩进的代码块没有任何标记，一旦被当成段落合并就彻底毁掉。判断方法是：

> 一行是 4+ 空格缩进、前面紧挨着空行、且最近的非空行不是列表项

本仓库扫描结果 **0 处**，所以脚本可以放心把缩进当「列表续行的排版缩进」丢掉。**换一个仓库必须先跑这个探针**，别直接套用。

### 7. 换行符：CRLF / LF 要原样还回去

本仓库 `core.autocrlf=true`，188 个文件里 158 个是 CRLF、30 个是 LF。脚本的做法是**先探测文件用的是哪种，最后用同一种拼回去**：

```python
nl = '\r\n' if '\r\n' in text else '\n'
```

不做这件事，一次去折行就会把 158 个文件的每一行都标成改动，diff 变成 3 万行噪音，真正的内容改动完全看不见。

同时检查过：无 BOM、无行尾多余空格，所以不需要额外处理。

### 8. 中文没有空格，所以校验必须忽略空白

「内容没丢」这个判断不能逐字符比——去折行的本质就是删空格、删换行。正确做法是**去掉所有空白后比较**：

```python
re.sub(r'\s+', '', text)   # 两边相等 = 一个字都没丢、没重复
```

再叠加一组计数对比：代码 span 数、链接数、`[[wikilink]]` 数、`**` 数、fence 数、表格行数、链接定义数。两类校验都过，才算没改坏。

**为什么需要两组**：只比去空白内容，会漏掉「`**` 从 2 个变成 1 个」这种破坏（因为 `*` 不是空白）；只比计数，会漏掉「文字被吃掉了但标记数量不变」。本仓库两组都是 0 失败。

### 9. Windows 上 `/tmp` 在 Git Bash 和原生 Python 之间不是同一个路径

Git Bash 的 `/tmp` 是 `C:\Users\<user>\AppData\Local\Temp`，但 Windows 原生 Python 不认 `/tmp/...`，会报 `FileNotFoundError`。

**解决**：所有 Python 脚本调用都用 `python -I <Git-Bash 可见的路径>`，因为 Git Bash 在把参数传给 Python 之前会做路径转换；但**脚本内部**用 `/tmp` 拼接的路径（比如 `verify.py` 的 `/tmp/reflow/orig/`）由 Python 自己解析，就会失败。

可靠做法是用 `cygpath -w /tmp` 先拿到 Windows 路径，或把中间产物放在仓库外的固定 Windows 目录。**不要**把备份放在仓库里——`git status` 会变脏，且 `git add -A` 有把它们提交进去的风险。

### 10. 还原也要验证，`cp` 可能因文件被占用失败

中途修工具时用 `cp` 从备份还原 188 个文件，其中一个报了 `Permission denied`（编辑器或索引进程持有句柄），于是工作区留下 1 个脏文件。发现方式是还原后跑 `git status --short | wc -l`，期望 0。

**解决**：还原后必须确认 `git status` 干净；个别失败的文件用 `git checkout -- <path>` 兜底。**不要**在还原不完整的情况下继续改写，否则「原文件」备份与实际内容不再对应，后面的结构校验全部失真。

### 11. 扫描脚本也要跳过 frontmatter，否则会报一个改不掉的折行

技能文件本身有 YAML 头，`description:` 按规范就是一行长文本。第一版扫描脚本不认 frontmatter，把它当成「两行被切开的段落」报了出来：

```
files_with_wrap=1 total_para_runs=1 total_continuation_lines=1
```

而 `reflow.py` 是对的（它把 frontmatter 整块原样复制），所以改写后复扫仍然是 1——一个**永远修不好的告警**。这类误报最危险的地方在于：下次有人跑复扫，会以为工具坏了或者有段落漏了，然后去「修」一个不该动的地方。

**解决**：扫描脚本和改写脚本必须用同一套 frontmatter 判断。文件第一行是 `---` 时，整块跳到下一个 `---` 再开始数。

**教训**：**改写器和检查器必须共享同一份「什么是结构」的定义**，否则检查器的结论不能用来验收改写器。

## 什么时候不该用这个脚本

- **英文技术文档按句一行会过长**。本仓库统一处理了（`AGENTS.md` 的要求是「一切 Markdown」），但如果对方只要求中文，就按 `CJK` 命中过滤段落，别动英文。
- **不要在 `.gitattributes` 钉了 `-text` 的目录里跑**。本仓库 `core/fixtures/**` 是逐字节比对的语料，虽然里面没有 `.md`，但同样的规则适用：先确认目标文件不是字节级 fixture。
- **不要顺手格式化代码块内容**。脚本原样复制代码块，这是刻意的——里面的注释可能是对真实字节的说明。

## 提交

一次去折行是**纯排版改动**，单独成一条提交，正文写清「为什么」：

```
docs: 全仓库 Markdown 去折行，中文段落一句话一行

AGENTS.md §1.3 新增「一切 Markdown 内容避免折行」。中文没有词间空格，
一段话在 100 列处被硬回车切开之后，改一个词要手工重排整段，diff 里
一行改动会炸成三行，grep 完整句子永远搜不到。

166 个文件被改写（188 个入库 .md 中 22 个本来就没有折行）。
代码块、表格、标题、分隔线、链接定义、嵌套列表逐项保持原样；
去掉空白后的正文内容与改写前逐文件比对完全一致。

工具与校验脚本在 .agents/skills/markdown-reflow/scripts/。
```

提交前跑一遍复扫确认 `files_with_wrap=0`，否则说明有段落被漏掉（常见原因是它紧跟在某种被当成结构行的东西后面）。
