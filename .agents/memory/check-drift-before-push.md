# push 之前必须检查落后情况，merge 上游文档重写后必须逐条核对

**每次 `git push` 前先 fetch，比对 `origin/main...main`。**

**为什么**：上游会持续前进，也会**重写历史**。2026-11-23 一天内出现过一次 79 commits 的 force update，以及把 `9b04096` 改成 `96a807d`。不先比对就 push，轻则被拒，重则把别人的提交覆盖掉。

```bash
git fetch origin main
git rev-list --left-right --count origin/main...main   # 左=落后，右=领先
```

落后 >0 且历史被重写过时：先备份（分支 + `format-patch`），再落到新 base 上，**不要直接 `--force`**。确需改写已推送历史时用 `--force-with-lease=main:<远端当前SHA>`，显式钉住期望值 ——不带期望值的 `--force-with-lease` 在别的客户端刚 fetch 过时会失去保护。

## 比「落后了没有」更容易漏的一步：merge 之后逐条核对

**比对落后只回答「要不要先同步」，不回答「同步完了我写的东西还在不在」。** 上游如果整段重写过同一个文件（`AGENTS.md`、`.agents/memory/README.md` 这类索引和清单文件最容易中招），merge 会按上游的版本落地那一段，本地新增的**条目**就静默消失了——文件在、`git status` 干净、`git log` 也看不出丢了什么。

2026-11-24 真实发生：本地给 `.agents/memory/README.md` 加的两行索引（`core-is-not-a-server-yet`、`run-fence-geojson-sources`），在上游 `4c12fc8` 重排整张索引表时被覆盖掉。两个 `.md` 文件本身还在，但索引里没有入口，翻目录找不到——**文件存在 ≠ 记忆还在**。

所以 merge 上游之后、push 之前，对每个「上游也改过、本地也改过」的文件补一遍：

```bash
# 1. 找出两边都动过的文件
git log --oneline --name-only <merge-base>..origin/main | sort -u > /tmp/theirs
git log --oneline --name-only <merge-base>..HEAD       | sort -u > /tmp/ours
comm -12 /tmp/theirs /tmp/ours

# 2. 对每个这样的文件，列出「本地有、现在没了」的行
git diff <merge-base>..HEAD -- <file> | grep '^-'      # 本地加过什么
grep -c '<本地那条的锚点>' <file>                        # 现在还在不在

# 3. 索引/清单类文件（README 的目录表、memory 的索引表）额外做一次
#    「每个 .md 文件是否都有索引行」的全量比对
```

**判据**：一个 `.md` 文件如果没有任何索引行或链接指向它，就等于不存在。索引表重排后要按「文件 → 索引行」全量核对一次，而不是只 diff 文本。

相关：[[develop-on-origin-no-fork]]、[[squash-not-cherry-pick]]、[[ai-docs-are-not-committed-alone]]
