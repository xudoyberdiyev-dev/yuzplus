"""PostgreSQL log (log_min_duration_statement=0) → normallashtirilgan soʻrovlar: eng koʻp vaqt, eng koʻp marta (N+1 belgisi)."""
import re, sys, json
agg = {}
cur = None
pat = re.compile(r"duration: ([\d.]+) ms\s+execute [^:]*:\s*(.*)")
for line in open(sys.argv[1], errors="ignore"):
    m = pat.search(line)
    if not m:
        continue
    ms = float(m.group(1)); q = m.group(2).strip()
    q = re.sub(r"'[^']*'", "?", q)
    q = re.sub(r"\$\d+", "?", q)
    q = re.sub(r"\b\d+\b", "?", q)
    q = re.sub(r"\(\?(,\s*\?)+\)", "(?...)", q)
    q = re.sub(r"\s+", " ", q)[:400]
    a = agg.setdefault(q, [0, 0.0, 0.0])
    a[0] += 1; a[1] += ms; a[2] = max(a[2], ms)
tot = sum(a[0] for a in agg.values())
print("PG_TOTAL", tot, "distinct", len(agg))
for q, a in sorted(agg.items(), key=lambda kv: -kv[1][1])[:30]:
    print("PG_TIME " + json.dumps({"n": a[0], "total_ms": round(a[1]), "max_ms": round(a[2], 1), "avg_ms": round(a[1]/a[0], 2), "q": q}, ensure_ascii=False))
for q, a in sorted(agg.items(), key=lambda kv: -kv[1][0])[:30]:
    print("PG_FREQ " + json.dumps({"n": a[0], "total_ms": round(a[1]), "avg_ms": round(a[1]/a[0], 2), "q": q}, ensure_ascii=False))
for q, a in sorted(agg.items(), key=lambda kv: -kv[1][2])[:20]:
    print("PG_MAX " + json.dumps({"n": a[0], "max_ms": round(a[2], 1), "q": q}, ensure_ascii=False))
