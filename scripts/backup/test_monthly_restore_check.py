"""TK-18: oylik tiklash sinovi skriptining Railway'siz qismlari.

  python3 -m unittest discover -s scripts/backup -p 'test_*.py' -v
PostgreSQL bilan (solishtiruv SQL va «faqat o'qish»): RESTORE_CHECK_TEST_PG=postgresql://user@host:port/db
(bo'sh bazada vaqtinchalik sxema yaratiladi va oxirida o'chiriladi).
"""
from __future__ import annotations

import datetime as dt
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import monthly_restore_check as m  # noqa: E402

PG_ID, BE_ID, OTHER_ID, TEMP_ID = "pg-prod", "be-prod", "frontend-prod", "tmp-1"
METRICS = {
    "tables": 163, "flyway": 155, "product": 249, "counterparty": 4, "sales_order": 16, "stock_move": 321,
    "party_ledger": 18, "money_move": 5, "audit_log": 1120, "employee": 35, "cash_total": "1989045.00",
    "customer_debt": "1522800.00", "stock_qty": "18202211", "money_md5": "6520c986aaaaaaaaaaaaaaaaaaacaef7",
    "last_audit": "2026-12-16T15:14:28Z",
}


class GuardTest(unittest.TestCase):
    def test_production_ids_rejected(self):
        for sid in (PG_ID, BE_ID):
            with self.assertRaises(m.SafetyError):
                m.assert_safe_target(sid, "pitr-sinov-20270103-0230", {PG_ID, BE_ID}, set())

    def test_pre_existing_rejected(self):
        with self.assertRaises(m.SafetyError):
            m.assert_safe_target(OTHER_ID, "pitr-sinov-20270103-0230", {PG_ID, BE_ID}, {OTHER_ID})

    def test_wrong_prefix_rejected(self):
        for name in ("Postgres", "Postgres-restored-20270103-0230", "medix-backend", "sinov-pitr-1", ""):
            with self.assertRaises(m.SafetyError):
                m.assert_safe_target(TEMP_ID, name, {PG_ID, BE_ID}, set())

    def test_empty_id_rejected(self):
        with self.assertRaises(m.SafetyError):
            m.assert_safe_target("", "pitr-sinov-x", {PG_ID}, set())

    def test_safe_target_passes(self):
        m.assert_safe_target(TEMP_ID, "pitr-sinov-20270103-0230", {PG_ID, BE_ID}, {PG_ID, BE_ID, OTHER_ID})
        m.assert_safe_target(TEMP_ID, "zaxira-sinov-1", {PG_ID, BE_ID}, set())

    def test_volume_guard(self):
        with self.assertRaises(m.SafetyError):
            m.assert_safe_volume("vol-prod", TEMP_ID, TEMP_ID, {"vol-prod"})
        with self.assertRaises(m.SafetyError):
            m.assert_safe_volume("vol-new", PG_ID, TEMP_ID, {"vol-prod"})
        m.assert_safe_volume("vol-new", TEMP_ID, TEMP_ID, {"vol-prod"})

    def test_service_name_tashkent(self):
        now = dt.datetime(2027, 1, 2, 21, 30, tzinfo=dt.timezone.utc)  # 03.01 02:30 Toshkent
        self.assertEqual(m.new_service_name(now), "pitr-sinov-20270103-0230")


class CompareTest(unittest.TestCase):
    def test_equal(self):
        c = m.compare_metrics(METRICS, dict(METRICS), "2026-12-16T16:04:55Z")
        self.assertEqual(c.status, "OK")
        self.assertTrue(all(ok for *_, ok in c.rows))

    def test_diff_without_later_writes_fails(self):
        r = dict(METRICS, money_move=4, cash_total="1000.00")
        c = m.compare_metrics(METRICS, r, "2026-12-16T16:04:55Z")
        self.assertEqual(c.status, "FAIL")
        bad = {k for k, _, _, ok in c.rows if not ok}
        self.assertEqual(bad, {"money_move", "cash_total"})

    def test_diff_with_later_writes_is_drift(self):
        o = dict(METRICS, audit_log=1121, last_audit="2026-12-16T16:10:00Z")
        c = m.compare_metrics(o, METRICS, "2026-12-16T16:04:55Z")
        self.assertEqual(c.status, "DRIFT")
        self.assertTrue(c.writes_after_target)

    def test_restored_without_migrations_fails(self):
        c = m.compare_metrics(METRICS, dict(METRICS, flyway=None), "2026-12-16T16:04:55Z")
        self.assertEqual(c.status, "FAIL")

    def test_original_unavailable(self):
        c = m.compare_metrics(None, METRICS, "2026-12-16T16:04:55Z")
        self.assertEqual(c.status, "OK")

    def test_money_format(self):
        self.assertEqual(m.fmt_money("1989045.00"), "1\u00a0989\u00a0045,00")
        self.assertEqual(m.fmt_money("-5.5"), "-5,50")
        self.assertEqual(m.fmt_money("0"), "0,00")
        self.assertEqual(m.fmt_value("stock_qty", "18202211"), "18\u00a0202\u00a0211")


class FakeRailway:
    """Railway API o'rnida: chaqiruvlarni yozib boradi."""

    def __init__(self, token="t", kind="auto", *, workflow="Complete", deploy="SUCCESS", orig_url=True):
        self.calls: list[tuple] = []
        self.svcs = {PG_ID: "Postgres", BE_ID: "medix-backend", OTHER_ID: "frontend"}
        self.vols = [{"id": "vi-pg", "serviceId": PG_ID, "volume": {"id": "vol-prod", "name": "postgres-volume"}}]
        self.workflow, self.deploy, self.orig_url = workflow, deploy, orig_url
        self.kind = "project"

    def gql(self, *a, **k):
        raise AssertionError("FakeRailway.gql chaqirilmasligi kerak")

    def project_token_scope(self):
        return "proj", "env"

    def project(self, pid):
        return {"environments": {"edges": [{"node": {"id": "env", "name": "production"}}]},
                "services": {"edges": [{"node": {"id": i, "name": n}} for i, n in self.svcs.items()]}}

    def services(self, pid):
        return dict(self.svcs)

    def volume_instances(self, pid, eid):
        return [dict(v) for v in self.vols]

    def pitr_restore(self, vi, target, name):
        self.calls.append(("pitr_restore", vi, target, name))
        self.svcs[TEMP_ID] = name
        self.vols.append({"id": "vi-tmp", "serviceId": TEMP_ID, "volume": {"id": "vol-tmp", "name": "postgres-restored"}})
        return "wf-1"

    def workflow_status(self, wf):
        return self.workflow, None

    def latest_deployment_status(self, sid, eid):
        assert sid == TEMP_ID
        return self.deploy

    def tcp_proxies(self, sid, eid):
        assert sid == TEMP_ID, "TCP proxy faqat vaqtinchalik xizmatga"
        return []

    def tcp_proxy_create(self, sid, eid):
        assert sid == TEMP_ID, "TCP proxy faqat vaqtinchalik xizmatga"
        self.calls.append(("tcp_proxy_create", sid))
        return {"id": "px", "domain": "x.proxy.example", "proxyPort": 12345}

    def variables(self, pid, eid, sid):
        if sid == PG_ID:
            return {"DATABASE_PUBLIC_URL": "postgresql://u:p@orig.example:1/railway"} if self.orig_url else {}
        return {"DATABASE_PUBLIC_URL": "postgresql://u:p2@x.proxy.example:12345/railway"}

    def service_delete(self, sid, eid):
        self.calls.append(("service_delete", sid))
        assert sid not in (PG_ID, BE_ID, OTHER_ID)
        self.svcs.pop(sid, None)

    def volume_delete(self, vid):
        self.calls.append(("volume_delete", vid))
        assert vid != "vol-prod"
        self.vols = [v for v in self.vols if v["volume"]["id"] != vid]


class FlowTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.env = mock.patch.dict(os.environ, {"STATE_DIR": self.tmp.name, "RAILWAY_RESTORE_TOKEN": "tok",
                                                "GITHUB_ACTIONS": "false"}, clear=False)
        self.env.start()
        for k in ("RAILWAY_PROJECT_ID", "RAILWAY_ENVIRONMENT_ID", "RAILWAY_PG_SERVICE_ID", "RAILWAY_BACKEND_SERVICE_ID"):
            os.environ.pop(k, None)

    def tearDown(self):
        self.env.stop()
        self.tmp.cleanup()

    def run_flow(self, fake, metrics_by_host):
        def fake_read(env):
            return metrics_by_host[env["PGHOST"]]
        with mock.patch.object(m, "read_metrics", fake_read), mock.patch.object(m, "wait_sql_ready", lambda e, d: None):
            rc = m.cmd_run(rw_factory=lambda t, k: fake, sleep=lambda s: None)
            rc2 = m.cmd_cleanup(rw_factory=lambda t, k: fake)
        return rc, rc2, m.load_state()

    def test_success_flow_restores_to_new_service_and_cleans_up(self):
        fake = FakeRailway()
        rc, rc2, st = self.run_flow(fake, {"orig.example": METRICS, "x.proxy.example": dict(METRICS)})
        self.assertEqual((rc, rc2), (0, 0))
        self.assertEqual(st["comparison"]["status"], "OK")
        self.assertEqual(st["cleanup"], {"status": "deleted"})
        restore = [c for c in fake.calls if c[0] == "pitr_restore"][0]
        self.assertEqual(restore[1], "vi-pg")
        self.assertTrue(restore[3].startswith("pitr-sinov-"))
        self.assertIn(("service_delete", TEMP_ID), fake.calls)
        self.assertIn(("volume_delete", "vol-tmp"), fake.calls)
        self.assertNotIn(TEMP_ID, fake.svcs)
        self.assertIn(PG_ID, fake.svcs)
        self.assertIsNotNone(st["rto_min"])
        msg = m.build_message(st)
        self.assertIn("✅", msg)
        self.assertIn("oʻchirildi", msg)

    def test_mismatch_fails_but_still_cleans_up(self):
        fake = FakeRailway()
        rc, rc2, st = self.run_flow(fake, {"orig.example": METRICS, "x.proxy.example": dict(METRICS, product=1)})
        self.assertEqual(rc, 1)
        self.assertEqual(rc2, 0)
        self.assertEqual(st["comparison"]["status"], "FAIL")
        self.assertNotIn(TEMP_ID, fake.svcs)
        self.assertIn("YIQILDI", m.build_message(st))

    def test_failed_workflow_reports_error_and_cleans_up(self):
        fake = FakeRailway(workflow="Error")
        rc, rc2, st = self.run_flow(fake, {})
        self.assertEqual(rc, 1)
        self.assertEqual(st["status"], "error")
        self.assertNotIn(TEMP_ID, fake.svcs)
        self.assertEqual(st["cleanup"], {"status": "deleted"})

    def test_failed_deploy_still_cleans_up(self):
        fake = FakeRailway(deploy="CRASHED")
        rc, rc2, st = self.run_flow(fake, {})
        self.assertEqual(rc, 1)
        self.assertIn("CRASHED", st["error"])
        self.assertNotIn(TEMP_ID, fake.svcs)

    def test_original_without_public_url(self):
        fake = FakeRailway(orig_url=False)
        rc, _, st = self.run_flow(fake, {"x.proxy.example": METRICS})
        self.assertEqual(rc, 0)
        self.assertFalse(st["original_available"])
        self.assertIn("solishtirilmadi", m.build_message(st))

    def test_cleanup_refuses_tampered_state(self):
        """Holat fayliga production id tushib qolsa ham — o'chirmaydi."""
        fake = FakeRailway()
        m.save_state({"status": "error", "service_name": "pitr-sinov-x", "service_id": PG_ID, "project_id": "proj",
                      "environment_id": "env", "protected_ids": [PG_ID, BE_ID], "pre_existing_ids": [],
                      "pre_volume_ids": ["vol-prod"]})
        rc = m.cmd_cleanup(rw_factory=lambda t, k: fake)
        self.assertEqual(rc, 1)
        self.assertEqual([c for c in fake.calls if c[0].endswith("delete")], [])
        self.assertEqual(m.load_state()["cleanup"]["status"], "error")

    def test_cleanup_refuses_renamed_service(self):
        fake = FakeRailway()
        fake.svcs[TEMP_ID] = "Postgres"
        m.save_state({"status": "error", "service_name": "pitr-sinov-x", "service_id": TEMP_ID, "project_id": "proj",
                      "environment_id": "env", "protected_ids": [PG_ID, BE_ID], "pre_existing_ids": [PG_ID, BE_ID],
                      "pre_volume_ids": ["vol-prod"]})
        self.assertEqual(m.cmd_cleanup(rw_factory=lambda t, k: fake), 1)
        self.assertEqual([c for c in fake.calls if c[0].endswith("delete")], [])

    def test_cleanup_waits_for_late_service(self):
        """Vaqt tugab, xizmat keyinroq paydo bo'lsa ham — o'chiriladi (yetim qolmaydi)."""
        fake = FakeRailway()
        m.save_state({"status": "error", "service_name": "pitr-sinov-late", "workflow_id": "wf-1", "project_id": "proj",
                      "environment_id": "env", "protected_ids": [PG_ID, BE_ID],
                      "pre_existing_ids": [PG_ID, BE_ID, OTHER_ID], "pre_volume_ids": ["vol-prod"]})
        ticks = []

        def sleep(_):
            ticks.append(1)
            if len(ticks) == 2:
                fake.svcs[TEMP_ID] = "pitr-sinov-late"
        self.assertEqual(m.cmd_cleanup(rw_factory=lambda t, k: fake, sleep=sleep), 0)
        self.assertIn(("service_delete", TEMP_ID), fake.calls)
        self.assertEqual(m.load_state()["cleanup"], {"status": "deleted"})

    def test_existing_name_refuses_to_start(self):
        fake = FakeRailway()
        name = m.new_service_name(dt.datetime(2027, 1, 2, 21, 30, tzinfo=dt.timezone.utc))
        fake.svcs["old"] = name
        rc = m.cmd_run(rw_factory=lambda t, k: fake, now=lambda: dt.datetime(2027, 1, 2, 21, 30, tzinfo=dt.timezone.utc),
                       sleep=lambda s: None)
        self.assertEqual(rc, 1)
        self.assertEqual([c for c in fake.calls if c[0] == "pitr_restore"], [])

    def test_token_missing_is_not_failure(self):
        os.environ["RAILWAY_RESTORE_TOKEN"] = ""
        self.assertEqual(m.cmd_run(rw_factory=lambda t, k: self.fail("API chaqirilmasin")), 0)
        st = m.load_state()
        self.assertEqual(st["status"], "token_missing")
        self.assertEqual(m.cmd_cleanup(rw_factory=lambda t, k: self.fail("API chaqirilmasin")), 0)
        self.assertIn("token kutilmoqda", m.build_message(st))

    def test_conn_env_hides_url(self):
        env = m.conn_env("postgresql://us%40r:p%23ss@h.example:5433/db")
        self.assertEqual((env["PGUSER"], env["PGPASSWORD"], env["PGHOST"], env["PGPORT"], env["PGDATABASE"]),
                         ("us@r", "p#ss", "h.example", "5433", "db"))
        self.assertIn("default_transaction_read_only=on", env["PGOPTIONS"])

    def test_mask_emitted_in_actions(self):
        os.environ["GITHUB_ACTIONS"] = "true"
        with mock.patch("builtins.print") as p:
            m.conn_env("postgresql://u:secretpw@h.example:5433/db")
        printed = " ".join(str(c.args[0]) for c in p.call_args_list)
        self.assertIn("::add-mask::secretpw", printed)
        self.assertIn("::add-mask::h.example", printed)


FIXTURE = """
CREATE TABLE flyway_schema_history (installed_rank INT, success BOOL);
CREATE TABLE product (id INT); CREATE TABLE counterparty (id INT); CREATE TABLE sales_order (id INT);
CREATE TABLE stock_move (id INT); CREATE TABLE employee (id INT);
CREATE TABLE party_ledger (id INT, side VARCHAR(8), amount NUMERIC(18,2));
CREATE TABLE money_move (id INT, amount NUMERIC(18,2));
CREATE TABLE audit_log (id INT, occurred_at TIMESTAMPTZ);
CREATE TABLE stock_balance (qty INT);
INSERT INTO flyway_schema_history VALUES (1, true), (155, true), (156, false);
INSERT INTO product SELECT generate_series(1, 249);
INSERT INTO party_ledger VALUES (1, 'CUSTOMER', 1522800.00), (2, 'SUPPLIER', 10.00);
INSERT INTO money_move VALUES (1, 1989000.00), (2, 45.00);
INSERT INTO audit_log VALUES (1, '2026-12-16 15:14:28+00');
INSERT INTO stock_balance VALUES (18202200), (11);
"""


@unittest.skipUnless(os.environ.get("RESTORE_CHECK_TEST_PG"), "RESTORE_CHECK_TEST_PG berilmagan")
class PostgresTest(unittest.TestCase):
    """Haqiqiy PostgreSQL: solishtiruv SQL ishlaydi va ulanish yozishni rad etadi."""

    @classmethod
    def setUpClass(cls):
        cls.url = os.environ["RESTORE_CHECK_TEST_PG"]
        base = m.conn_env(cls.url)
        base.pop("PGOPTIONS")
        cls.admin = {**{k: v for k, v in os.environ.items() if not k.startswith("PG")}, **base}
        subprocess.run(["psql", "-X", "-q", "-v", "ON_ERROR_STOP=1"], input=FIXTURE, env=cls.admin, check=True,
                       capture_output=True, text=True)

    @classmethod
    def tearDownClass(cls):
        drop = ("DROP TABLE IF EXISTS flyway_schema_history, product, counterparty, sales_order, stock_move, "
                "employee, party_ledger, money_move, audit_log, stock_balance;")
        subprocess.run(["psql", "-X", "-q", "-c", drop], env=cls.admin, check=True, capture_output=True)

    def test_metrics(self):
        got = m.read_metrics(m.conn_env(self.url))
        self.assertEqual(got["flyway"], 155)
        self.assertEqual(got["product"], 249)
        self.assertEqual(got["cash_total"], "1989045.00")
        self.assertEqual(got["customer_debt"], "1522800.00")
        self.assertEqual(got["stock_qty"], "18202211")
        self.assertEqual(got["last_audit"], "2026-12-16T15:14:28Z")
        self.assertEqual(len(got["money_md5"]), 32)
        self.assertGreaterEqual(got["tables"], 10)
        self.assertEqual(m.compare_metrics(got, json.loads(json.dumps(got)), "2026-12-16T16:00:00Z").status, "OK")

    def test_connection_is_read_only(self):
        env = {**{k: v for k, v in os.environ.items() if not k.startswith("PG")}, **m.conn_env(self.url)}
        out = subprocess.run(["psql", "-X", "-q", "-c", "INSERT INTO product VALUES (999)"], env=env,
                             capture_output=True, text=True)
        self.assertNotEqual(out.returncode, 0)
        self.assertIn("read-only", out.stderr)


if __name__ == "__main__":
    unittest.main()
