#!/usr/bin/env python3
"""pick.py — 按轮换规则挑选本批应核实的知识文件。

规则（AGENTS.md §7 / .agents/skills/knowledge-rotate/SKILL.md）：
  每轮取「按 updated 排序最早、且 updated < 本轮日期」的前
  ceil(总数/10) 篇；已在本轮被中途核实过的文件由调用方通过
  --skip 排除。

updated 为空或缺失的文件视为从未核实过，优先进入候选。

用法：
  python -I pick.py <knowledge-dir> <今天日期 YYYY-MM-DD> [--skip 文件名]...
输出：
  每行一篇：updated<TAB>文件名
"""
import sys
from pathlib import Path


def ceil_div(a: int, b: int) -> int:
    return -(-a // b)


def parse_frontmatter(text: str) -> dict:
    """返回 frontmatter 的字段 dict。文件不以 --- 开头时返回 {}。"""
    if not text.startswith("---"):
        return {}
    end = text.find("\n---", 3)
    if end == -1:
        return {}
    meta = {}
    for line in text[3:end].splitlines():
        if ":" in line and not line.startswith((" ", "\t")):
            k, _, v = line.partition(":")
            meta[k.strip()] = v.strip()
    return meta


def main() -> None:
    args = sys.argv[1:]
    if len(args) < 2:
        sys.exit(__doc__)
    knowledge_dir = Path(args[0])
    today = args[1]
    skip = set()
    if "--skip" in args:
        i = args.index("--skip")
        skip = {s.lstrip("-") for s in args[i + 1:]}

    entries = []
    total = 0
    for p in sorted(knowledge_dir.glob("*.md")):
        if p.name == "README.md":
            continue
        total += 1
        meta = parse_frontmatter(p.read_text(encoding="utf-8"))
        updated = meta.get("updated", "")
        entries.append((updated, p.name))

    batch = ceil_div(total, 10)
    # updated 空者排最前（视为最旧），其余按 updated 升序；同日期按文件名稳定排序
    entries.sort(key=lambda e: (e[0] == "", e[0], e[1]))
    picked = [e for e in entries if e[1] not in skip and (not e[0] or e[0] < today)]
    for updated, name in picked[:batch]:
        print(f"{updated or '?'}\t{name}")
    print(f"# total={total} batch={batch} picked<={batch} skipped={len(skip)}",
          file=sys.stderr)


if __name__ == "__main__":
    main()
