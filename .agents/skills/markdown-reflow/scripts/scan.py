import sys, os, io, re, json

CJK = re.compile(r'[\u3400-\u4dbf\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]')

def is_struct(line):
    s = line.strip()
    if not s: return True
    if s.startswith(('#','|','>','```','~~~','---','===','*','-','+','<')): return True
    if re.match(r'^\d+[.)]\s', s): return True
    if re.match(r'^\[[^\]]+\]:', s): return True
    return False

def scan(path):
    raw = io.open(path, 'rb').read()
    text = raw.decode('utf-8')
    nl = '\r\n' if '\r\n' in text else '\n'
    lines = text.split(nl)
    infence = False
    wrapped = 0
    para_runs = 0
    i = 0
    # YAML frontmatter is not prose: `description:` is one long line by spec, and
    # reflow.py copies the block verbatim, so counting it would report a wrap that
    # no rewrite is allowed to remove.
    if lines and lines[0].strip() == '---':
        i = 1
        while i < len(lines):
            if lines[i].strip() == '---':
                i += 1
                break
            i += 1
    while i < len(lines):
        s = lines[i].strip()
        if s.startswith('```') or s.startswith('~~~'):
            infence = not infence
            i += 1; continue
        if infence or is_struct(lines[i]):
            i += 1; continue
        # start of a plain paragraph
        run = [i]
        j = i + 1
        while j < len(lines) and lines[j].strip() and not is_struct(lines[j]):
            run.append(j); j += 1
        if len(run) > 1 and any(CJK.search(lines[k]) for k in run):
            para_runs += 1
            wrapped += len(run) - 1
        i = j
    return para_runs, wrapped, len(lines)

files = [l.strip() for l in sys.stdin if l.strip()]
tot_runs = tot_wrapped = tot_lines = 0
rows = []
for f in files:
    try:
        r, w, n = scan(f)
    except Exception as e:
        print("ERR", f, e); continue
    tot_runs += r; tot_wrapped += w; tot_lines += n
    if r: rows.append((w, r, n, f))
rows.sort(reverse=True)
print(f"files_with_wrap={len(rows)} total_para_runs={tot_runs} total_continuation_lines={tot_wrapped} total_lines={tot_lines}")
print("--- top 30 ---")
for w, r, n, f in rows[:30]:
    print(f"{w:5d} cont  {r:5d} paras  {n:6d} lines  {f}")
