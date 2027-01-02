"""scripts/ci-test-shards.py sinovi (CI: «Backend (Java 25, Gradle)» job’i, verify’dan oldin).

Ishga tushirish: python3 -I -m unittest discover -s scripts -p 'test_ci_test_shards.py'
Skript CLI sifatida (subprocess) chaqiriladi — chiqish kodi va ::error:: matni tekshiriladi.
"""
import json
import os
import subprocess
import sys
import tempfile
import unittest

SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ci-test-shards.py")
PLAN = "a.ATest 0\nb.BTest 1\nc.CTest 2\n"
CLASSES = {0: ["a.ATest"], 1: ["b.BTest"], 2: ["c.CTest"]}


def run(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run([sys.executable, "-I", SCRIPT, *args], capture_output=True, text=True)


class VerifyTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.base = self.tmp.name

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def shard(self, n: int, tests: int = 5, skipped: int = 0, classes: list[str] | None = None) -> None:
        d = os.path.join(self.base, f"backend-shard-{n}")
        os.makedirs(d)
        data = {"shard": n, "count": 3, "tests": tests, "skipped": skipped, "failures": 0, "errors": 0,
                "classes": CLASSES[n] if classes is None else classes}
        with open(os.path.join(d, "summary.json"), "w") as f:
            json.dump(data, f)
        with open(os.path.join(d, "plan.txt"), "w") as f:
            f.write(PLAN)

    def test_hammasi_joyida(self) -> None:
        for n in range(3):
            self.shard(n)
        r = run("verify", self.base)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("jami: 15 (5 + 5 + 5)", r.stdout)

    def test_nol_testli_shard_xato(self) -> None:
        self.shard(0)
        self.shard(1, tests=0, classes=[])
        self.shard(2)
        r = run("verify", self.base)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("::error::", r.stderr)
        self.assertIn("Shard 1: 0 ta test", r.stderr)

    def test_hamma_test_skipped_xato(self) -> None:
        self.shard(0)
        self.shard(1)
        self.shard(2, tests=4, skipped=4)
        r = run("verify", self.base)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("Shard 2: hamma 4 test oʻtkazib yuborilgan", r.stderr)

    def test_qisman_skipped_otadi(self) -> None:
        self.shard(0)
        self.shard(1, tests=4, skipped=3)
        self.shard(2)
        self.assertEqual(run("verify", self.base).returncode, 0)

    def test_shard_papkasi_yoq(self) -> None:
        self.shard(0)
        self.shard(2)
        r = run("verify", self.base, "3")
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("toʻliq emas", r.stderr)

    def test_shard_papkasi_yoq_count_summarydan(self) -> None:
        self.shard(0)
        self.shard(1)
        r = run("verify", self.base)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("toʻliq emas", r.stderr)

    def test_bosh_papka(self) -> None:
        r = run("verify", self.base)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("papka yoʻq", r.stderr)

    def test_summary_json_yoq(self) -> None:
        for n in range(3):
            self.shard(n)
        os.remove(os.path.join(self.base, "backend-shard-1", "summary.json"))
        r = run("verify", self.base)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("::error::Fayl topilmadi", r.stderr)


class SummaryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.backend = os.path.join(self.tmp.name, "backend")
        self.results = os.path.join(self.backend, "build/test-results/test")
        self.out = os.path.join(self.tmp.name, "out")
        os.makedirs(self.results)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def xml(self, name: str, tests: int, skipped: int = 0) -> None:
        cases = "".join(f'<testcase name="t{i}" classname="{name}"/>' for i in range(tests))
        with open(os.path.join(self.results, f"TEST-{name}.xml"), "w") as f:
            f.write(f'<testsuite name="{name}" tests="{tests}" skipped="{skipped}" failures="0" errors="0" '
                    f'time="1.5">{cases}</testsuite>')

    def summary(self) -> tuple[subprocess.CompletedProcess, dict]:
        r = run("summary", self.backend, "1", self.out, "3")
        with open(os.path.join(self.out, "summary.json")) as f:
            return r, json.load(f)

    def test_oddiy(self) -> None:
        self.xml("a.ATest", 3)
        r, data = self.summary()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual((data["tests"], data["count"], data["classes"]), (3, 3, ["a.ATest"]))

    def test_xml_yoq(self) -> None:
        r, data = self.summary()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("Shard 1: 0 ta test", r.stderr)
        self.assertEqual(data["tests"], 0)

    def test_xml_bor_testcase_yoq(self) -> None:
        self.xml("a.ATest", 0)
        r, _ = self.summary()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("0 ta test", r.stderr)

    def test_hammasi_skipped(self) -> None:
        self.xml("a.ATest", 2, skipped=2)
        r, _ = self.summary()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("oʻtkazib yuborilgan (skipped)", r.stderr)


if __name__ == "__main__":
    unittest.main()
