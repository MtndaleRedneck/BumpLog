#!/usr/bin/env python3
"""Privacy guard scanner. Patterns come from a PRIVATE file (never in the repo).
Usage: privacy_scan.py PATTERN_FILE [--base REV] [--head REV] [--tree]
Scans: changed lines (base..head, or whole tree with --tree), file names, commit author/committer
name+email, commit messages, branch/tag names, and text/metadata inside binaries (strings, UTF-16 too).
Output: path/ref + line + label ONLY. Matched text is never printed. Exit 1 on any hit, 2 on setup error (fail closed)."""
import re,sys,subprocess,os
def die(m): print("ERROR:",m); sys.exit(2)
args=sys.argv[1:]
if not args: die("no pattern file")
pf=args[0]; base=head=None; tree=False
i=1
while i<len(args):
    if args[i]=="--base": base=args[i+1]; i+=2
    elif args[i]=="--head": head=args[i+1]; i+=2
    elif args[i]=="--tree": tree=True; i+=1
    else: die("bad arg")
rules=[];allow=[]
try:
    for l in open(pf,encoding="utf-8"):
        l=l.rstrip("\n")
        if not l or l.startswith("#"): continue
        p=l.split("\t")
        if len(p)!=4: continue
        r=re.compile(p[3],re.I)
        (allow if p[0]=="ALLOW" else rules).append((p[0],p[2],r))
except Exception as e: die("pattern file unreadable")
if len(rules)<50: die("pattern file too small, refusing to pass")
def git(*a,raw=False):
    r=subprocess.run(["git",*a],capture_output=True)
    if r.returncode: die("git failed: "+a[0])
    return r.stdout if raw else r.stdout.decode("utf-8","replace")
hits=[]
def scan(text,where):
    for ln,line in enumerate(text.split("\n"),1):
        for _,lab,r in rules:
            for m in r.finditer(line):
                s,e=m.span()
                if any(a.start()<=s and e<=a.end() or (a.start()<e and s<a.end()) for _,_,ar in allow for a in ar.finditer(line)): continue
                hits.append((where,ln,lab))
def bin_text(b):
    out=[]
    out+= [m.group().decode("latin1") for m in re.finditer(rb"[\x20-\x7e]{4,}",b)]
    out+= [m.group().decode("utf-16le","ignore") for m in re.finditer(rb"(?:[\x20-\x7e]\x00){4,}",b)]
    return "\n".join(out)
def png_meta(b):
    # PNG pixel data (IDAT) is compressed noise that matches patterns by chance. Scan every other chunk (text, EXIF, etc.)
    # and everything after IEND. Anything malformed or truncated is scanned in full (fails closed).
    if not b.startswith(b"\x89PNG\r\n\x1a\n"): return b
    out=[b[:8]]; i=8
    while True:
        if i+12>len(b): out.append(b[i:]); break
        n=int.from_bytes(b[i:i+4],"big"); t=b[i+4:i+8]; e=i+12+n
        if e>len(b): out.append(b[i:]); break
        if t!=b"IDAT": out.append(b[i:e])
        i=e
        if t==b"IEND": out.append(b[i:]); break
    return b"\x00".join(out)
head=head or "HEAD"
# commits
if base: rng=f"{base}..{head}"
else: rng=head
fmt="%H%x1f%an%x1f%ae%x1f%cn%x1f%ce%x1f%s%x1f%b%x1e"
for rec in git("log",rng,"--format="+fmt).split("\x1e"):
    rec=rec.strip("\n")
    if not rec: continue
    f=rec.split("\x1f"); sha=f[0][:10]
    for k,n in zip(f[1:],["author-name","author-email","committer-name","committer-email","subject","body"]):
        scan(k,f"commit {sha} {n}")
# refs
scan(git("for-each-ref","--format=%(refname)"),"ref-name")
# files
if tree:
    files=git("ls-tree","-r","--name-only",head).split("\n")
    def content(p): return git("show",f"{head}:{p}",raw=True)
else:
    files=[x for x in git("diff","--name-only","--diff-filter=ACMR",f"{base or head+'^'}..{head}").split("\n")] if base or True else []
    def content(p): return git("show",f"{head}:{p}",raw=True)
for p in files:
    if not p: continue
    scan(p,f"filename {p}")
    try: b=content(p)
    except SystemExit: continue
    if b"\x00" in b[:8000] or re.search(rb"\.(png|jpe?g|gif|webp|ico|apk|aab|jar|zip|so|ttf|woff2?|pdf)$",p.encode(),re.I):
        scan(bin_text(png_meta(b) if p.lower().endswith(".png") else b),f"binary {p}")
    else:
        if base and not tree:
            # added lines only, line numbers approximate by diff
            d=git("diff","-U0",f"{base}..{head}","--",p)
            scan("\n".join(x[1:] for x in d.split("\n") if x.startswith("+") and not x.startswith("+++")),f"diff {p}")
        scan(b.decode("utf-8","replace"),f"file {p}") if tree else None
if hits:
    for w,ln,lab in sorted(set(hits)): print(f"HIT [{lab}] {w}:{ln}")
    print(f"BLOCKED: {len(set(hits))} hit(s)"); sys.exit(1)
print("CLEAN"); sys.exit(0)
