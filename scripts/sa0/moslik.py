#!/usr/bin/env python3
"""Eski reliz kodi yangi (yoki rollback qilingan) sxemada ishlaydimi — SQL darajasidagi tekshiruv.

Eski git ref’dagi Java matn bloklaridagi SQL’lar ikki bazada faqat TAHLIL qilinadi (psql \\gdesc — bajarilmaydi):
  1) eski bazada oʻtib, yangisida xato beradigan SQL;
  2) Java’da Integer deb oʻqiladigan (getObject) ustun BIGINT/NUMERIC boʻlib qolgan joylar (ClassCastException).
Boʻlaklab yigʻiladigan (dinamik) SQL’lar eski bazada ham tahlil boʻlmaydi — ular «tekshirilmadi» soniga kiradi.

Ishlatish: python3 scripts/sa0/moslik.py <eski-ref> <eski-baza> <yangi-baza>   (PGHOST/PGPORT/PGUSER muhitdan)
Chiqish kodi: 0 — mos, 1 — topilma bor.
"""
import re
import subprocess
import sys

ref, old_db, new_db = sys.argv[1:4]
SRC = "backend/src/main/java"


def git(*a):
    return subprocess.run(["git", *a], capture_output=True, text=True, check=True).stdout


def positional(sql):
    """:nom va ? → $n (satr, izoh va :: tegilmaydi)."""
    out, i, names = "", 0, {}
    for m in re.finditer(r"'(?:[^']|'')*'|--[^\n]*|::|:([a-zA-Z_]\w*)|\?", sql):
        out += sql[i:m.start()]
        i = m.end()
        if m[1] or m[0] == "?":
            key = m[1] or f"?{len(names)}"
            out += f"${names.setdefault(key, len(names) + 1)}"
        else:
            out += m[0]
    return out + sql[i:]


queries, int_reads = [], {}
for path in git("ls-tree", "-r", "--name-only", ref, SRC).split():
    if not path.endswith(".java"):
        continue
    text = git("show", f"{ref}:{path}")
    int_reads[path] = set(re.findall(r'\(Integer\)\s*\w+\.getObject\("(\w+)"\)|getObject\("(\w+)",\s*Integer\.class\)', text))
    int_reads[path] = {a or b for a, b in int_reads[path]}
    lits = [(m.start(), m[1]) for m in re.finditer(r'"""\n(.*?)"""', text, re.S)]
    lits += [(m.start(), m[1]) for m in re.finditer(r'(?<!")"((?:[^"\\\n]|\\.)*)"(?!")', text)]
    for pos, s in lits:
        q = positional(s.replace("\\n", "\n").strip())
        if (re.match(r"(?is)(select|with|insert|update|delete)\b.*\b(from|into|set|select)\b", q)
                and q.count("'") % 2 == 0 and q.count('"') % 2 == 0 and "\\" not in q):
            queries.append((path, text[:pos].count("\n") + 1, q))


def describe(db):
    script = "\\set VERBOSITY terse\n" + "".join(f"\\echo @@{n}\n{q}\n\\gdesc\n" for n, (_, _, q) in enumerate(queries))
    out = subprocess.run(["psql", "-d", db, "-qXAt"], input=script, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True).stdout
    return {int(p.split("\n", 1)[0]): p.split("\n", 1)[1].strip() for p in out.split("@@")[1:]}


old, new = describe(old_db), describe(new_db)
good = [n for n in range(len(queries)) if "ERROR" not in old.get(n, "ERROR")]
found = 0
for n in good:
    path, line, _ = queries[n]
    where = f"{path.split('yuzplus/')[-1]}:{line}"
    if "ERROR" in new.get(n, "ERROR"):
        found += 1
        print(f"XATO  {where}  {new.get(n, '')[:200]}")
        continue
    was = dict(x.rsplit("|", 1) for x in old[n].split("\n") if "|" in x)
    now = dict(x.rsplit("|", 1) for x in new[n].split("\n") if "|" in x)
    for col, typ in was.items():
        if typ == "integer" and now.get(col) in ("bigint", "numeric") and col in int_reads[path]:
            found += 1
            print(f"TUR   {where}  {col}: {typ} → {now[col]} (Java’da Integer deb oʻqiladi)")
print(f"SQL: {len(queries)} ta, tekshirildi {len(good)}, tekshirilmadi (dinamik) {len(queries) - len(good)}, topilma {found}")
sys.exit(1 if found else 0)
