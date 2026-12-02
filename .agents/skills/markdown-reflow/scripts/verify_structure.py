import sys, io, re
sys.stdout.reconfigure(encoding='utf-8')

def blocks(text):
    """Return (code_blocks, table_line_count, refdefs, fence_count)."""
    nl='\r\n' if '\r\n' in text else '\n'
    lines=text.split(nl)
    codes=[]; cur=None; tables=0; refs=0; fences=0
    for l in lines:
        s=l.strip()
        if s.startswith('```') or s.startswith('~~~'):
            fences+=1
            if cur is None:
                cur=[l]
            else:
                cur.append(l); codes.append('\n'.join(cur)); cur=None
            continue
        if cur is not None:
            cur.append(l); continue
        if re.match(r'^\s*\|', l): tables+=1
        if re.match(r'^\s*\[[^\]]+\]:\s*\S', l): refs+=1
    return codes, tables, refs, fences

def main():
    a, b = sys.argv[1], sys.argv[2]
    ta = io.open(a, encoding='utf-8').read()
    tb = io.open(b, encoding='utf-8').read()
    ca, ka, ra, fa = blocks(ta)
    cb, kb, rb, fb = blocks(tb)
    ok = True
    if ca != cb:
        print(f"  CODE BLOCKS DIFFER ({len(ca)} vs {len(cb)})"); ok=False
    if fa != fb:
        print(f"  FENCE COUNT DIFFERS ({fa} vs {fb})"); ok=False
    if ka != kb:
        print(f"  TABLE LINES DIFFER ({ka} vs {kb})"); ok=False
    if ra != rb:
        print(f"  REFDEFS DIFFER ({ra} vs {rb})"); ok=False
    print(("OK   " if ok else "FAIL ") + a)
    return 0 if ok else 1

sys.exit(main())
