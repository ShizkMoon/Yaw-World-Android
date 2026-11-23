"""Join soft-wrapped Markdown lines so a CJK paragraph is one line.

Untouched, verbatim:
  fenced code (``` / ~~~), tables (| ...), headings, horizontal rules,
  reference-style link definitions, YAML frontmatter.

Joined:
  plain paragraphs, list items (marker + its continuation lines), and blockquote
  runs (each `>` line's payload is joined, the `>` prefix repeated once).

Seam rule: no space when either side of the seam is CJK, one space otherwise;
hard break (two trailing spaces) is honoured and kept.
"""
import sys, io, re

CJK = re.compile(r'[\u3400-\u4dbf\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]')
FENCE = re.compile(r'^\s*(```|~~~)')
HEADING = re.compile(r'^#{1,6}\s')
HR = re.compile(r'^\s*([-*_])(\s*\1){2,}\s*$')
LIST = re.compile(r'^(\s*)([-*+]|\d+[.)])\s+(.*)$')
QUOTE = re.compile(r'^\s*>\s?(.*)$')
REFDEF = re.compile(r'^\s*\[[^\]]+\]:\s*\S')
TABLE = re.compile(r'^\s*\|')
FRONT = re.compile(r'^---\s*$')

# Inline markup that must not decide the seam: the character *inside* the span does.
LEFT_SKIP = "*_`)]}>"
RIGHT_SKIP = "*_`([{<"

def _left_real(s):
    i = len(s) - 1
    while i >= 0 and s[i] in LEFT_SKIP:
        i -= 1
    return s[i] if i >= 0 else ''

def _right_real(s):
    i = 0
    while i < len(s) and s[i] in RIGHT_SKIP:
        i += 1
    return s[i] if i < len(s) else ''

def seam(out, nxt):
    """Join two wrapped pieces.

    No space only when the characters either side of the seam are both CJK: Chinese prose wraps
    mid-sentence, so the break stands for nothing there. Every other seam was a word boundary in
    a Latin run, so it stands for one space. Markdown delimiters (`**`, backticks, brackets) are
    transparent to this test, otherwise `` `x.kt` `` + CJK would lose its space and `` **粗** `` +
    。 would gain one.
    """
    if not out:
        return nxt
    a, b = _left_real(out), _right_real(nxt)
    if a and b and CJK.match(a) and CJK.match(b):
        return out + nxt
    return out + ' ' + nxt

def join_pieces(pieces):
    out = ''
    for p in pieces:
        out = seam(out, p)
    return out

def is_boundary(line):
    s = line.strip()
    if not s:
        return True
    return bool(FENCE.match(line) or HEADING.match(line) or HR.match(line)
                or TABLE.match(line) or REFDEF.match(line))

def reflow(text):
    nl = '\r\n' if '\r\n' in text else '\n'
    lines = text.split(nl)
    out = []
    i, n = 0, len(lines)

    # YAML frontmatter: copy verbatim
    if lines and FRONT.match(lines[0]):
        out.append(lines[0]); i = 1
        while i < n:
            out.append(lines[i])
            if FRONT.match(lines[i]):
                i += 1
                break
            i += 1

    while i < n:
        line = lines[i]
        s = line.strip()

        if FENCE.match(line):
            tok = FENCE.match(line).group(1)
            out.append(line); i += 1
            while i < n:
                out.append(lines[i])
                if FENCE.match(lines[i]) and FENCE.match(lines[i]).group(1) == tok:
                    i += 1
                    break
                i += 1
            continue

        if is_boundary(line):
            out.append(line); i += 1
            continue

        # blockquote run: join payloads, keep a single '>' prefix
        qm = QUOTE.match(line)
        if qm:
            pieces = [qm.group(1).strip()]
            j = i + 1
            while j < n:
                q2 = QUOTE.match(lines[j])
                if not q2 or FENCE.match(lines[j]):
                    break
                pieces.append(q2.group(1).strip())
                j += 1
            out.append('> ' + join_pieces(pieces))
            i = j
            continue

        lm = LIST.match(line)
        if lm:
            indent, marker, first = lm.groups()
            pieces = [first.strip()]
            j = i + 1
            hard = first.endswith('  ')
            while j < n and not hard:
                nxt = lines[j]
                if is_boundary(nxt) or LIST.match(nxt) or QUOTE.match(nxt):
                    break
                pieces.append(nxt.strip())
                hard = nxt.strip().endswith('  ')
                j += 1
            out.append(f"{indent}{marker} " + join_pieces(pieces))
            i = j
            continue

        pieces = [s]
        j = i + 1
        hard = s.endswith('  ')
        while j < n and not hard:
            nxt = lines[j]
            if is_boundary(nxt) or LIST.match(nxt) or QUOTE.match(nxt):
                break
            pieces.append(nxt.strip())
            hard = nxt.strip().endswith('  ')
            j += 1
        out.append(join_pieces(pieces))
        i = j

    return nl.join(out)

def main():
    changed = 0
    for path in sys.argv[1:]:
        raw = io.open(path, 'rb').read()
        text = raw.decode('utf-8')
        new = reflow(text)
        if new != text:
            io.open(path, 'wb').write(new.encode('utf-8'))
            changed += 1
    print(f"rewrote {changed} files")

if __name__ == '__main__':
    main()
