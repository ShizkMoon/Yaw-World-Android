#!/usr/bin/env python3
"""Print the earliest-carved carved dex blobs that are byte-identical dedup-wise,
plus which of them contain a given class-descriptor needle."""
import sys, glob, hashlib
sys.path.insert(0, __file__.rsplit('/',1)[0])
from dexparse import Dex
d = sys.argv[1]
needle = sys.argv[2] if len(sys.argv) > 2 else None
seen = {}
for p in sorted(glob.glob(d + '/*.dex')):
    h = hashlib.sha1(open(p,'rb').read()).hexdigest()
    seen.setdefault(h, (p, []))[1].append(p)
print(f'files={sum(len(v[1]) for v in seen.values())} distinct={len(seen)}')
for h,(p,ps) in sorted(seen.items(), key=lambda kv: -len(kv[1][1])):
    size = __import__('os').path.getsize(p)
    hit = ''
    if needle:
        try:
            d_ = Dex(p)
            hit = 'HIT' if needle in d_.class_names() else ''
        except Exception as e:
            hit = 'ERR:' + str(e)[:30]
    print(f'{size:9d}  n={len(ps):2d}  {p}  {hit}')
