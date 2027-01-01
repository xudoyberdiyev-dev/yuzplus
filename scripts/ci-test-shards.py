#!/usr/bin/env python3
"""CI: backend test shard'lari (build.gradle.kts → -PshardCount/-PshardIndex).

summary <backend-dir> <shard-index> <out-dir> [shard-count]
    build/test-results/test/*.xml dan test sonlari va bajarilgan klasslar roʻyxati,
    build/test-shard-plan.txt nusxasi → <out-dir> (artifact sifatida yuklanadi).
    shard-count (CI: strategy.job-total) summary.json ga "count" boʻlib yoziladi.

verify <dir-with-shard-subdirs> [shard-count]
    shard-count berilmasa — natijalardagi "count" dan (hammasida bir xil boʻlishi shart).
    Aynan shard-count ta natija bor (reja ham 0..shard-count−1); har shard rejasi bir xil; har bajarilgan klass aynan oʻz shard’ida va faqat bitta shard’da.
    Jami test sonini chiqaradi.
"""
import glob
import json
import os
import sys
# Faqat CI’ning oʻz Gradle JUnit hisobotlari oʻqiladi (tashqi XML emas); Python 3 expat XXE’ni standart rad etadi.
import xml.etree.ElementTree as ET  # nosemgrep: python.lang.security.use-defused-xml.use-defused-xml


def summary(backend_dir: str, shard: str, out_dir: str, count: str | None = None) -> None:
    os.makedirs(out_dir, exist_ok=True)
    tests = skipped = failures = errors = 0
    classes = set()
    times: dict[str, float] = {}
    for path in glob.glob(os.path.join(backend_dir, "build/test-results/test/*.xml")):
        root = ET.parse(path).getroot()
        tests += int(root.get("tests", 0))
        skipped += int(root.get("skipped", 0))
        failures += int(root.get("failures", 0))
        errors += int(root.get("errors", 0))
        cls = root.get("name", "").split("$")[0]
        classes.add(cls)
        times[cls] = times.get(cls, 0.0) + float(root.get("time", 0) or 0)
    data = {
        "shard": int(shard),
        "count": int(count) if count is not None else None,
        "tests": tests,
        "skipped": skipped,
        "failures": failures,
        "errors": errors,
        "classes": sorted(classes),
    }
    with open(os.path.join(out_dir, "summary.json"), "w") as f:
        json.dump(data, f, indent=1)
    plan = os.path.join(backend_dir, "build/test-shard-plan.txt")
    if os.path.exists(plan):
        with open(plan) as src, open(os.path.join(out_dir, "plan.txt"), "w") as dst:
            dst.write(src.read())
    for cls, t in sorted(times.items(), key=lambda kv: -kv[1])[:25]:
        print(f"{t:8.1f}s {cls}")
    print(f"Jami klass vaqti: {sum(times.values()):.1f}s")
    print(
        f"::notice::Shard {shard}: {tests} test ({skipped} oʻtkazib yuborilgan, "
        f"{failures} yiqilgan, {errors} xato), {len(classes)} klass"
    )


def verify(base: str, expected: int | None = None) -> None:
    summaries, plans = [], []
    for d in sorted(glob.glob(os.path.join(base, "*"))):
        with open(os.path.join(d, "summary.json")) as f:
            summaries.append(json.load(f))
        with open(os.path.join(d, "plan.txt")) as f:
            plans.append(f.read())
    if expected is None:
        counts = {s.get("count") for s in summaries}
        if len(counts) != 1 or None in counts:
            sys.exit(f"::error::Shard soni aniqlanmadi (summary.json \"count\"): {sorted(map(str, counts))}")
        expected = counts.pop()
    if len(summaries) != expected or sorted(s["shard"] for s in summaries) != list(range(expected)):
        sys.exit(f"::error::Shard natijalari toʻliq emas: {len(summaries)} ta, kutilgan {expected}")
    if any(p != plans[0] for p in plans):
        sys.exit("::error::Shard rejalari farq qiladi")
    plan = dict(line.split() for line in plans[0].splitlines() if line.strip())
    bad = sorted(c for c, s in plan.items() if not s.isdigit() or int(s) >= expected)
    if bad:
        sys.exit(f"::error::Rejada shard oraligʻidan tashqari klass: {bad[:10]}")
    seen: dict[str, int] = {}
    problems = []
    for s in summaries:
        for c in s["classes"]:
            if c in seen:
                problems.append(f"{c} ikki shard’da: {seen[c]} va {s['shard']}")
            seen[c] = s["shard"]
            if plan.get(c) != str(s["shard"]):
                problems.append(f"{c} shard {s['shard']} da bajarildi, reja: {plan.get(c)}")
    if problems:
        sys.exit("::error::" + "; ".join(problems[:20]))
    total = sum(s["tests"] for s in summaries)
    parts = " + ".join(str(s["tests"]) for s in summaries)
    print(f"::notice::Backend testlar jami: {total} ({parts}), {len(seen)} klass, rejada {len(plan)} klass fayli")


if __name__ == "__main__":
    if sys.argv[1] == "summary":
        summary(*sys.argv[2:6])
    elif sys.argv[1] == "verify":
        verify(sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else None)
    else:
        sys.exit("summary|verify")
