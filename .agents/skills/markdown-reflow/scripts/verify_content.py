import sys, io, re, glob, os
sys.stdout.reconfigure(encoding='utf-8')

# Compare: number of inline code spans, link occurrences, bold markers, and
# overall character multiset (whitespace-insensitive) so nothing was dropped or duplicated.
def norm(text):
    t = text.replace('\r\n','\n')
    # strip all whitespace to compare content only
    return re.sub(r'\s+', '', t)

def counts(text):
    t = text.replace('\r\n','\n')
    return dict(
        code_spans = len(re.findall(r'`[^`\n]+`', t)),
        links = len(re.findall(r'\[[^\]]*\]\([^)]*\)', t)),
        wikilinks = len(re.findall(r'\[\[[^\]]+\]\]', t)),
        bold = t.count('**'),
        fences = len(re.findall(r'^\s*(?:```|~~~)', t, re.M)),
    )

bad=0
for f in sys.argv[1:]:
    a=f"/tmp/reflow/orig/{f}"
    if not os.path.exists(a): continue
    ta=io.open(a,encoding='utf-8').read()
    tb=io.open(f,encoding='utf-8').read()
    ca,cb=counts(ta),counts(tb)
    diffs={k:(ca[k],cb[k]) for k in ca if ca[k]!=cb[k]}
    # content equality ignoring whitespace
    same = norm(ta)==norm(tb)
    if diffs or not same:
        bad+=1
        print(f"{f}")
        if diffs: print("   counts:",diffs)
        if not same:
            na,nb=norm(ta),norm(tb)
            print(f"   non-ws content differs: len {len(na)} -> {len(nb)}")
            # find first divergence
            for i,(x,y) in enumerate(zip(na,nb)):
                if x!=y:
                    print(f"   first diff at {i}: ...{na[max(0,i-40):i+40]}...")
                    print(f"                      ...{nb[max(0,i-40):i+40]}...")
                    break
print(f"\nfiles with differences: {bad}")
