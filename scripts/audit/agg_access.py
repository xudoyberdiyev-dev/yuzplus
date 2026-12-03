"""Tomcat access log (%m %U %s %{ms}T) → endpoint boʻyicha vaqt statistikasi (audit)."""
import re, sys, glob, statistics, json
rows = {}
for f in glob.glob(sys.argv[1] + "/*"):
    for line in open(f, errors="ignore"):
        p = line.split()
        if len(p) < 4 or not p[1].startswith("/api/"):
            continue
        m, u, s, ms = p[0], p[1], p[2], p[3]
        try:
            ms = int(ms)
        except ValueError:
            continue
        u = re.sub(r"/[0-9a-f]{8}-[0-9a-f-]{27,}", "/:id", u)
        u = re.sub(r"/\d+(?=/|$)", "/:id", u)
        rows.setdefault(f"{m} {u}", []).append((ms, s))
out = []
for k, v in rows.items():
    t = sorted(x[0] for x in v)
    out.append({"ep": k, "n": len(t), "p50": t[len(t)//2], "p95": t[min(len(t)-1, int(len(t)*0.95))], "max": t[-1], "avg": round(statistics.mean(t), 1),
                "err5": sum(1 for x in v if x[1].startswith("5")), "err4": sum(1 for x in v if x[1].startswith("4") and x[1] != "401")})
print("ACCESS_TOTAL", sum(o["n"] for o in out), "endpoints", len(out))
for o in sorted(out, key=lambda o: -o["p95"])[:40]:
    print("ACCESS_SLOW " + json.dumps(o, ensure_ascii=False))
for o in sorted(out, key=lambda o: -o["n"])[:25]:
    print("ACCESS_FREQ " + json.dumps(o, ensure_ascii=False))
for o in out:
    if o["err5"]:
        print("ACCESS_5XX " + json.dumps(o, ensure_ascii=False))
