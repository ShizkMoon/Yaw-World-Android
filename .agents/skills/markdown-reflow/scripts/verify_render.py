"""Catch the one thing the other verifiers cannot: a space rendered between two CJK characters.

Why a separate check: `verify_content.py` strips all whitespace, so it proves the text survived but
is blind to the exact thing this whole exercise is about — GFM renders a soft line break as a
space, and between two Chinese characters that space is visible pollution. A file can pass every
other check and still read wrong.

The check is source-level on purpose: after reflowing, a paragraph is one line, so any `CJK SPACE
CJK` sequence in the source is either (a) a real space someone wrote, or (b) a leftover wrap. Both
are worth seeing. Renderers are not consulted — cmark-gfm has no CJK awareness, pandoc needs
`east_asian_line_breaks`, and the whole point is to stop depending on which one the reader uses.

Usage:  python -I verify_render.py FILE...
Exit:   0 clean, 1 findings (printed with line numbers and context)
"""
import sys, io, re

sys.stdout.reconfigure(encoding='utf-8')

CJK = r'\u3400-\u4dbf\u4e00-\u9fff'
# A space (or more) with CJK on both sides.
SUSPECT = re.compile(f'([{CJK}])[ \\t]+(?=[{CJK}])')

def scan(path):
    text = io.open(path, encoding='utf-8').read()
    lines = text.replace('\r\n', '\n').split('\n')
    infence = False
    hits = []
    for i, line in enumerate(lines, 1):
        s = line.strip()
        if s.startswith('```') or s.startswith('~~~'):
            infence = not infence
            continue
        if infence:
            continue
        for m in SUSPECT.finditer(line):
            start = max(0, m.start() - 20)
            end = min(len(line), m.end() + 20)
            hits.append((i, line[start:end]))
    return hits

def main():
    total = 0
    for path in sys.argv[1:]:
        hits = scan(path)
        if hits:
            total += len(hits)
            print(f"{path}: {len(hits)} CJK-gap(s)")
            for line_no, ctx in hits[:10]:
                print(f"  {line_no}: …{ctx}…")
            if len(hits) > 10:
                print(f"  … and {len(hits) - 10} more")
    if total:
        print(f"\n{total} CJK gap(s) found. These render as a visible space in Chinese text.")
        print("Most are a leftover wrap; a few are spaces someone typed on purpose — judge each.")
        return 1
    print("clean: no CJK-gap found")
    return 0

if __name__ == '__main__':
    sys.exit(main())
