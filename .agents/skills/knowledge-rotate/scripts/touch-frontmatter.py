#!/usr/bin/env python3
"""touch-frontmatter.py — 核实完知识后刷新 frontmatter 的 updated 日期。

对每个文件：
  - 已有 `updated:` 行 → 原位替换为今天
  - 没有 updated 但有 frontmatter → 在 frontmatter 末尾追加
  - 没有 frontmatter → 新建一个含 name/updated 的头

用法：
  python -I touch-frontmatter.py <knowledge-dir> <文件名>.md... <今天日期 YYYY-MM-DD>
（文件名相对 knowledge-dir；日期必须是最后一个参数）
"""
import re
import sys
from pathlib import Path


def main() -> None:
    args = sys.argv[1:]
    if len(args) < 3:
        sys.exit(__doc__)
    knowledge_dir = Path(args[0])
    today = args[-1]
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", today):
        sys.exit(f"最后一个参数须为 YYYY-MM-DD，得到：{today}")

    for name in args[1:-1]:
        path = knowledge_dir / name
        if not path.is_file():
            sys.exit(f"不存在：{path}")
        text = path.read_text(encoding="utf-8")
        if text.startswith("---"):
            end = text.find("\n---", 3)
            if end == -1:
                sys.exit(f"frontmatter 未闭合：{path}")
            head, body = text[: end + 4], text[end + 4 :]
            if re.search(r"^updated:", head, re.M):
                head = re.sub(
                    r"^updated:.*$", f"updated: {today}", head, flags=re.M
                )
            else:
                head = head.rstrip("\r\n") + f"\nupdated: {today}\n---\n"
        else:
            head = f"---\nname: {path.stem}\nupdated: {today}\n---\n"
            body = text
        # 正文开头必须留一个空行与 frontmatter 分隔。不能用 lstrip("\r\n")：
        # 那会把正文的首个换行也吃掉，导致 `---` 与一级标题贴在一起。
        # lstrip 只吃空行本身（\r、\n、全角/半角空格），再统一补回一个空行。
        body = body.lstrip("\r\n \t\u3000")
        path.write_text(head + "\n\n" + body, encoding="utf-8")
        print(f"{name}: updated={today}")


if __name__ == "__main__":
    main()
