#!/usr/bin/env python3
"""pick.py — 按轮换规则挑选本批应复查的记忆文件。

规则（AGENTS.md §7 / .agents/skills/memory-rotate/SKILL.md）：
  每轮取「按 created 排序最早、且 reviewed < 本轮日期」的前
  ceil(总数/10) 篇；已在本轮被中途修正过的文件由调用方通过
  --skip 排除。

created 为空或缺失的文件视为从未复查过，优先进入候选。

用法：
  python -I pick.py <memory-dir> <今天日期 YYYY-MM-DD> [--skip 文件名]...
输出：
  每行一篇：created<TAB>reviewed<TAB>文件名
"""
import sys
from pathlib import Path


def ceil_div(a: int, b: int) -> int:
    return -(-a // b)


def parse_frontmatter(text: str):
    """返回 (dict, 正文字节偏移)。文件不以 --- 开头时返回 ({}, 0)。"""
    if not text.startswith("---"):
        return {}, 0
    end = text.find("\n---", 3)
    if end == -1:
        return {}, 0
    meta = {}
    for line in text[3:end].splitlines():
        if ":" in line and not line.startswith((" ", "\t")):
            k, _, v = line.partition(":")
            meta[k.strip()] = v.strip()
    return meta, end + 4


def main() -> None:
    args = sys.argv[1:]
    if len(args) < 2:
        sys.exit(__doc__)
    memory_dir = Path(args[0])
    today = args[1]
    skip = set()
    if "--skip" in args:
        i = args.index("--skip")
        skip = {s.lstrip("-") for s in args[i + 1:]}

    entries = []
    total = 0
    for p in sorted(memory_dir.glob("*.md")):
        if p.name == "README.md":
            continue
        total += 1
        meta, _ = parse_frontmatter(p.read_text(encoding="utf-8"))
        created = meta.get("created", "")
        reviewed = meta.get("reviewed", "")
        entries.append((created, reviewed, p.name))

    batch = ceil_div(total, 10)
    # created 空者排最前（视为最旧），其余按 created 升序；同日期按文件名稳定排序
    entries.sort(key=lambda e: (e[0] == "", e[0], e[2]))
    picked = [e for e in entries if e[2] not in skip and (not e[1] or e[1] < today)]
    for created, reviewed, name in picked[:batch]:
        print(f"{created or '?'}\t{reviewed or '?'}\t{name}")
    print(f"# total={total} batch={batch} picked<={batch} skipped={len(skip)}",
          file=sys.stderr)


if __name__ == "__main__":
    main()
