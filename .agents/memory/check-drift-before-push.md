# push 之前必须检查落后情况

**每次 `git push` 前先 fetch，比对 `origin/main...main`。**

**为什么**：上游会持续前进，也会**重写历史**。2026-11-23 一天内出现过一次 79 commits 的
force update，以及把 `9b04096` 改成 `96a807d`。不先比对就 push，轻则被拒，重则把别人的提交
覆盖掉。

```bash
git fetch origin main
git rev-list --left-right --count origin/main...main   # 左=落后，右=领先
```

落后 >0 且历史被重写过时：先备份（分支 + `format-patch`），再落到新 base 上，**不要直接
`--force`**。确需改写已推送历史时用 `--force-with-lease=main:<远端当前SHA>`，显式钉住期望值
——不带期望值的 `--force-with-lease` 在别的客户端刚 fetch 过时会失去保护。

相关：[[develop-on-origin-no-fork]]、[[squash-not-cherry-pick]]
