#!/usr/bin/env python3
"""touch-frontmatter.py — 复查完记忆后刷新 frontmatter 的 reviewed 日期。

对每个文件：
  - 已有 `reviewed:` 行 → 原位替换为今天
  - 没有 reviewed 但有 frontmatter → 在 frontmatter 末尾追加
  - 没有 frontmatter → 新建一个含 name/created/reviewed 的头；
    created 不给时留空，由 pick.py 按最旧优先处理，下次复查时人工补。

用法：
  python -I touch-frontmatter.py <memory-dir> <文件名>.md... <今天日期 YYYY-MM-DD>
（文件名相对 memory-dir；日期必须是最后一个参数）
"""
import re
import sys
from pathlib import Path


def main() -> None:
    args = sys.argv[1:]
    if len(args) < 3:
        sys.exit(__doc__)
    memory_dir = Path(args[0])
    today = args[-1]
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", today):
        sys.exit(f"最后一个参数须为 YYYY-MM-DD，得到：{today}")

    for name in args[1:-1]:
        path = memory_dir / name
        if not path.is_file():
            sys.exit(f"不存在：{path}")
        text = path.read_text(encoding="utf-8")
        if text.startswith("---"):
            end = text.find("\n---", 3)
            if end == -1:
                sys.exit(f"frontmatter 未闭合：{path}")
            head, body = text[: end + 4], text[end + 4 :]
            if re.search(r"^reviewed:", head, re.M):
                head = re.sub(
                    r"^reviewed:.*$", f"reviewed: {today}", head, flags=re.M
                )
            else:
                head = head.rstrip("\r\n") + f"\nreviewed: {today}\n---\n"
        else:
            name_field = path.stem
            head = (
                f"---\nname: {name_field}\ncreated: \nreviewed: {today}\n---\n"
            )
            body = text
        # 正文开头必须留一个空行与 frontmatter 分隔。不能用 lstrip("\r\n")：
        # 那会把正文的首个换行也吃掉，导致 `---` 与一级标题贴在一起。
        # lstrip 只吃空行本身（\r、\n、全角/半角空格），再统一补回一个空行。
        body = body.lstrip("\r\n \t\u3000")
        path.write_text(head + "\n\n" + body, encoding="utf-8")
        print(f"{name}: reviewed={today}")


if __name__ == "__main__":
    main()
