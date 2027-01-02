#!/usr/bin/env python3
"""CI: backend test shard'lari (build.gradle.kts → -PshardCount/-PshardIndex).

summary <backend-dir> <shard-index> <out-dir> [shard-count]
    build/test-results/test/*.xml dan test sonlari va bajarilgan klasslar roʻyxati,
    build/test-shard-plan.txt nusxasi → <out-dir> (artifact sifatida yuklanadi).
    shard-count (CI: strategy.job-total) summary.json ga "count" boʻlib yoziladi.

verify <dir-with-shard-subdirs> [shard-count]
    shard-count berilmasa — natijalardagi "count" dan (hammasida bir xil boʻlishi shart).
    Aynan shard-count ta natija bor (reja ham 0..shard-count−1); har shard rejasi bir xil; har bajarilgan klass aynan oʻz shard’ida va faqat bitta shard’da.
    Har shard’da kamida bitta haqiqatan bajarilgan (oʻtkazib yuborilmagan) test boʻlishi shart — 0 testli shard xato
    (jimgina ishlamay qolgan testlarni yashirmaslik uchun). Jami test sonini chiqaradi.

summary ham bajarilgan test 0 boʻlsa (XML yoʻq, testcase yoʻq yoki hammasi skipped) summary.json ni yozib,
::error:: bilan nol boʻlmagan kod qaytaradi.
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
    xmls = glob.glob(os.path.join(backend_dir, "build/test-results/test/*.xml"))
    if not xmls:
        print(f"::warning::Shard {shard}: {backend_dir}/build/test-results/test/*.xml topilmadi (testlar ishlamadimi?)")
    for path in xmls:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as e:
            sys.exit(f"::error::JUnit XML buzilgan: {path}: {e}")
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
    problem = empty_shard_problem(data)
    if problem:
        sys.exit(f"::error::{problem}")


def empty_shard_problem(s: dict) -> str | None:
    """0 ta bajarilgan test — xato matni, aks holda None."""
    tests, skipped = s["tests"], s["skipped"]
    if tests <= 0:
        return f"Shard {s['shard']}: 0 ta test bajarildi ({len(s['classes'])} klass) — testlar jimgina ishlamay qolgan"
    if tests - skipped <= 0:
        return f"Shard {s['shard']}: hamma {tests} test oʻtkazib yuborilgan (skipped) — bajarilgan test yoʻq"
    return None


def verify(base: str, expected: int | None = None) -> None:
    summaries, plans = [], []
    for d in sorted(glob.glob(os.path.join(base, "*"))):
        if not os.path.isdir(d):
            sys.exit(f"::error::Shard natijalari ichida kutilmagan fayl (papka boʻlishi kerak): {d}")
        with open(os.path.join(d, "summary.json")) as f:
            summaries.append(json.load(f))
        with open(os.path.join(d, "plan.txt")) as f:
            plans.append(f.read())
    if not summaries:
        sys.exit(f"::error::Shard natijalari topilmadi: {base} ichida papka yoʻq")
    if expected is None:
        counts = {s.get("count") for s in summaries}
        if len(counts) != 1 or None in counts:
            sys.exit(f"::error::Shard soni aniqlanmadi (summary.json \"count\"): {sorted(map(str, counts))}")
        expected = counts.pop()
    if len(summaries) != expected or sorted(s["shard"] for s in summaries) != list(range(expected)):
        sys.exit(f"::error::Shard natijalari toʻliq emas: {len(summaries)} ta, kutilgan {expected}")
    if any(p != plans[0] for p in plans):
        sys.exit("::error::Shard rejalari farq qiladi")
    plan = {}
    for n, line in enumerate(plans[0].splitlines(), 1):
        if not line.strip():
            continue
        parts = line.split()
        if len(parts) != 2:
            sys.exit(f"::error::plan.txt {n}-qator notoʻgʻri (kutilgan: <klass> <shard>): {line!r}")
        plan[parts[0]] = parts[1]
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
    empty = [p for p in map(empty_shard_problem, summaries) if p]
    if empty:
        sys.exit("::error::" + "; ".join(empty))
    total = sum(s["tests"] for s in summaries)
    parts = " + ".join(str(s["tests"]) for s in summaries)
    print(f"::notice::Backend testlar jami: {total} ({parts}), {len(seen)} klass, rejada {len(plan)} klass fayli")


USAGE = (
    "Foydalanish: ci-test-shards.py summary <backend-dir> <shard-index> <out-dir> [shard-count]"
    " | verify <dir-with-shard-subdirs> [shard-count]"
)


class CliError(Exception):
    """Foydalanuvchiga ::error:: boʻlib chiqadigan xato (traceback’siz)."""


def fail(msg: str) -> None:
    raise CliError(msg)


def parse_int(value: str, what: str, minimum: int) -> int:
    try:
        n = int(value)
    except ValueError:
        fail(f"{what} butun son boʻlishi kerak, berilgan: {value!r}")
    if n < minimum:
        fail(f"{what} {minimum} dan kichik boʻlmasligi kerak, berilgan: {n}")
    return n


def main(argv: list[str]) -> None:
    if not argv:
        fail(USAGE)
    cmd, args = argv[0], argv[1:]
    if cmd == "summary":
        if len(args) not in (3, 4):
            fail(f"summary: 3 yoki 4 argument kerak, berilgan {len(args)}. {USAGE}")
        backend_dir, shard, out_dir = args[:3]
        index = parse_int(shard, "Shard raqami", 0)
        count = None
        if len(args) == 4:
            count = parse_int(args[3], "Shard soni", 1)
            if index >= count:
                fail(f"Shard raqami {index} shard sonidan ({count}) kichik boʻlishi kerak")
        if not os.path.isdir(backend_dir):
            fail(f"Backend papkasi topilmadi: {backend_dir}")
        summary(backend_dir, str(index), out_dir, None if count is None else str(count))
    elif cmd == "verify":
        if len(args) not in (1, 2):
            fail(f"verify: 1 yoki 2 argument kerak, berilgan {len(args)}. {USAGE}")
        base = args[0]
        if not os.path.isdir(base):
            fail(f"Shard natijalari papkasi topilmadi: {base}")
        expected = parse_int(args[1], "Shard soni", 1) if len(args) == 2 else None
        verify(base, expected)
    else:
        fail(f"Nomaʼlum buyruq: {cmd!r}. {USAGE}")


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except CliError as e:
        sys.exit(f"::error::{e}")
    except FileNotFoundError as e:
        sys.exit(f"::error::Fayl topilmadi: {e.filename}")
    except OSError as e:
        sys.exit(f"::error::Faylni oʻqib/yozib boʻlmadi: {e.filename}: {e.strerror}")
    except json.JSONDecodeError as e:
        sys.exit(f"::error::summary.json buzilgan: {e}")
    except ET.ParseError as e:
        sys.exit(f"::error::JUnit XML buzilgan: {e}")
    except (KeyError, TypeError, ValueError) as e:
        sys.exit(f"::error::Shard maʼlumotlari notoʻgʻri formatda: {type(e).__name__}: {e}")
