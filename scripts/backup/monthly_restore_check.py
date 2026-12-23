#!/usr/bin/env python3
"""TK-18: oylik avtomatik zaxiradan tiklash sinovi (Railway PITR → YANGI vaqtinchalik xizmat).

Buyruqlar (GitHub Actions `.github/workflows/restore-check.yml` ketma-ket chaqiradi):
  run      — PITR bilan yangi `pitr-sinov-YYYYMMDD-HHMM` xizmatiga tiklash → tayyor bo'lishini kutish →
             asl va tiklangan bazani FAQAT O'QIB solishtirish → natija STATE_DIR/state.json ga.
  cleanup  — faqat shu sinov yaratgan vaqtinchalik xizmat va uning volume'ini o'chirish (har holda).
  notify   — natijani egasiga Telegram'ga yuborish (muvaffaqiyat ham, xato ham).

Xavfsizlik (docs/zaxira-tiklash.md → «Oylik avtomatik sinov»):
  * Production Postgres/backend'ga hech narsa yozilmaydi, ular qayta ishga tushirilmaydi va tiklanmaydi:
    PITR restore Railway hujjati bo'yicha har doim yangi alohida xizmat yaratadi («source is never touched»).
  * O'chirish/ulanish nishoni `assert_safe_target` dan o'tadi: id production Postgres/backend id'siga yoki
    sinovdan OLDIN mavjud bo'lgan biror xizmat id'siga teng bo'lsa yoki nomi `pitr-sinov-`/`zaxira-sinov-`
    bilan boshlanmasa — darhol to'xtaydi.
  * Asl bazaga ulanish `default_transaction_read_only=on` + `BEGIN TRANSACTION READ ONLY`.
  * Repo ommaviy: logga faqat «mos/farq» va daqiqa chiqadi; raqamlar faqat Telegram'ga. Sirlar `::add-mask::`.
Tashqi kutubxona kerak emas (faqat Python 3 standart kutubxonasi + `psql`).
"""
from __future__ import annotations

import datetime as dt
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path

API_URL = "https://backboard.railway.com/graphql/v2"
SAFE_PREFIXES = ("pitr-sinov-", "zaxira-sinov-")
NAME_PREFIX = "pitr-sinov-"
TZ_TASHKENT = dt.timezone(dt.timedelta(hours=5))


class SafetyError(RuntimeError):
    """Himoya tekshiruvi: nishon production yoki begona resurs — hech narsa qilinmaydi."""


class RailwayError(RuntimeError):
    pass


# ---------------------------------------------------------------- himoya (Railway'siz sinaladi)

def assert_safe_target(service_id: str, name: str, protected_ids: set[str], pre_existing_ids: set[str]) -> None:
    """Vaqtinchalik xizmat ekaniga ishonch: aks holda SafetyError (o'chirish/ulanish to'xtaydi)."""
    if not service_id or not name:
        raise SafetyError("nishon id yoki nomi bo'sh")
    if service_id in {p for p in protected_ids if p}:
        raise SafetyError(f"nishon production xizmati ({name}) — to'xtatildi")
    if service_id in pre_existing_ids:
        raise SafetyError(f"nishon sinovdan oldin ham mavjud edi ({name}) — to'xtatildi")
    if not name.startswith(SAFE_PREFIXES):
        raise SafetyError(f"nishon nomi «{name}» pitr-sinov-/zaxira-sinov- bilan boshlanmaydi — to'xtatildi")


def assert_safe_volume(volume_id: str, attached_service_id: str, temp_service_id: str,
                       protected_volume_ids: set[str]) -> None:
    if not volume_id:
        raise SafetyError("volume id bo'sh")
    if volume_id in protected_volume_ids:
        raise SafetyError("volume sinovdan oldin mavjud edi (production) — to'xtatildi")
    if attached_service_id != temp_service_id:
        raise SafetyError("volume vaqtinchalik xizmatga ulanmagan — to'xtatildi")


def new_service_name(now: dt.datetime) -> str:
    return NAME_PREFIX + now.astimezone(TZ_TASHKENT).strftime("%Y%m%d-%H%M")


# ---------------------------------------------------------------- solishtirish (Railway'siz sinaladi)

# Bitta SELECT — bitta JSON qator. docs/zaxira-tiklash.md 16.12 jadvalidagi ko'rsatkichlar.
METRICS_SQL = """
SELECT json_build_object(
  'tables', (SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'),
  'flyway', (SELECT max(installed_rank) FROM flyway_schema_history WHERE success),
  'product', (SELECT count(*) FROM product),
  'counterparty', (SELECT count(*) FROM counterparty),
  'sales_order', (SELECT count(*) FROM sales_order),
  'stock_move', (SELECT count(*) FROM stock_move),
  'party_ledger', (SELECT count(*) FROM party_ledger),
  'money_move', (SELECT count(*) FROM money_move),
  'audit_log', (SELECT count(*) FROM audit_log),
  'employee', (SELECT count(*) FROM employee),
  'cash_total', (SELECT coalesce(sum(amount), 0)::text FROM money_move),
  'customer_debt', (SELECT coalesce(sum(amount), 0)::text FROM party_ledger WHERE side = 'CUSTOMER'),
  'stock_qty', (SELECT coalesce(sum(qty), 0)::text FROM stock_balance),
  'money_md5', (SELECT md5(coalesce(string_agg(id || ':' || amount, ',' ORDER BY id), '')) FROM money_move),
  'last_audit', (SELECT to_char(max(occurred_at) AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') FROM audit_log)
);
"""

METRIC_LABELS = {
    "tables": "public jadvallar",
    "flyway": "Flyway oxirgi migratsiya",
    "product": "product",
    "counterparty": "counterparty",
    "sales_order": "sales_order",
    "stock_move": "stock_move",
    "party_ledger": "party_ledger",
    "money_move": "money_move",
    "audit_log": "audit_log",
    "employee": "employee",
    "cash_total": "Kassa (money_move) jami",
    "customer_debt": "Mijozlar qarzi",
    "stock_qty": "Ombor qoldigʻi (qty) jami",
    "money_md5": "money_move md5",
    "last_audit": "Oxirgi audit yozuvi",
}


@dataclass
class Comparison:
    rows: list[tuple[str, object, object, bool]] = field(default_factory=list)
    writes_after_target: bool = False
    status: str = "OK"  # OK | DRIFT (farq bor, lekin asl bazada nishon vaqtidan keyin yozuv bor) | FAIL


def compare_metrics(original: dict | None, restored: dict, target_iso: str) -> Comparison:
    """Asl va tiklangan baza ko'rsatkichlarini solishtiradi.

    Tiklangan baza nishon vaqtidagi holat; asl baza keyin ham o'zgargan bo'lishi mumkin. Shu sabab farq bo'lsa-yu,
    asl bazadagi oxirgi audit yozuvi nishon vaqtidan keyin bo'lsa — DRIFT (ogohlantirish), aks holda FAIL.
    """
    cmp = Comparison()
    if not restored or not restored.get("flyway") or int(restored.get("flyway") or 0) < 1:
        cmp.status = "FAIL"
        for key in METRIC_LABELS:
            cmp.rows.append((key, (original or {}).get(key), (restored or {}).get(key), False))
        return cmp
    if original is None:  # asl bazaga ochiq ulanish yo'q — faqat tiklangan baza tirikligi tekshirildi
        for key in METRIC_LABELS:
            cmp.rows.append((key, None, restored.get(key), True))
        cmp.status = "OK"
        return cmp
    for key in METRIC_LABELS:
        o, r = original.get(key), restored.get(key)
        cmp.rows.append((key, o, r, str(o) == str(r)))
    last = original.get("last_audit")
    cmp.writes_after_target = bool(last and target_iso and parse_ts(last) > parse_ts(target_iso))
    if all(ok for _, _, _, ok in cmp.rows):
        cmp.status = "OK"
    elif cmp.writes_after_target:
        cmp.status = "DRIFT"
    else:
        cmp.status = "FAIL"
    return cmp


def parse_ts(value: str) -> dt.datetime:
    return dt.datetime.fromisoformat(value.replace("Z", "+00:00"))


def fmt_value(key: str, value: object) -> str:
    if value is None:
        return "—"
    if key in ("cash_total", "customer_debt"):
        return fmt_money(str(value))
    if key == "money_md5":
        s = str(value)
        return s[:8] + "…" + s[-5:] if len(s) > 13 else s
    if key == "last_audit":
        try:
            return parse_ts(str(value)).astimezone(TZ_TASHKENT).strftime("%d.%m.%Y %H:%M")
        except ValueError:
            return str(value)
    if isinstance(value, int) or (isinstance(value, str) and value.lstrip("-").isdigit()):
        return fmt_int(int(value))
    return str(value)


def fmt_int(n: int) -> str:
    return f"{n:,}".replace(",", "\u00a0")


def fmt_money(s: str) -> str:
    """'1989045.00' → '1 989 045,00' (U+00A0 minglar ajratgich, CLAUDE.md)."""
    neg = s.startswith("-")
    whole, _, frac = s.lstrip("-").partition(".")
    frac = (frac + "00")[:2]
    return ("-" if neg else "") + fmt_int(int(whole or "0")) + "," + frac


def log_comparison(cmp: Comparison) -> None:
    """Ommaviy logga raqamsiz: faqat ko'rsatkich nomi va mos/farq."""
    for key, _, _, ok in cmp.rows:
        print(f"  {METRIC_LABELS[key]}: {'mos' if ok else 'FARQ'}")


# ---------------------------------------------------------------- Telegram xabari

def build_message(state: dict) -> str:
    run_url = os.environ.get("RUN_URL", "")
    status = state.get("status")
    if status == "token_missing":
        return ("⏸ 100+: oylik zaxiradan tiklash sinovi oʻtkazilmadi — token kutilmoqda: RAILWAY_RESTORE_TOKEN "
                "(GitHub → Settings → Secrets → Actions; yoʻriqnoma: docs/zaxira-tiklash.md → «Oylik avtomatik sinov»).")
    lines: list[str] = []
    cmp = state.get("comparison") or {}
    cstatus = cmp.get("status")
    if status == "done" and cstatus == "OK":
        head = "✅ 100+: oylik zaxiradan tiklash sinovi oʻtdi"
    elif status == "done" and cstatus == "DRIFT":
        head = "⚠️ 100+: tiklash sinovi oʻtdi, lekin asl bazada nishon vaqtidan keyin yozuvlar bor (farq kutilgan)"
    else:
        head = "🔴 100+: oylik zaxiradan tiklash sinovi YIQILDI"
    lines.append(head)
    if state.get("target"):
        lines.append(f"Nishon vaqti: {fmt_value('last_audit', state['target'])} (Toshkent)")
    if state.get("rto_min") is not None:
        lines.append(f"Tiklash vaqti (RTO): {state['rto_min']} daqiqa")
    if state.get("service_name"):
        lines.append(f"Vaqtinchalik xizmat: {state['service_name']}")
    if state.get("error"):
        lines.append(f"Xato: {state['error']}")
    if not state.get("original_available", True):
        lines.append("Asl bazaga ochiq ulanish yoʻq — faqat tiklangan baza raqamlari (solishtirilmadi).")
    for key, o, r, ok in cmp.get("rows", []):
        mark = "✅" if ok else "❌"
        if state.get("original_available", True):
            lines.append(f"{mark} {METRIC_LABELS.get(key, key)}: {fmt_value(key, o)} / {fmt_value(key, r)}")
        else:
            lines.append(f"• {METRIC_LABELS.get(key, key)}: {fmt_value(key, r)}")
    if cmp.get("rows") and state.get("original_available", True):
        lines.append("(asl / tiklangan)")
    cl = state.get("cleanup") or {}
    if cl.get("status") == "deleted":
        lines.append("🧹 Vaqtinchalik xizmat va volume oʻchirildi.")
    elif cl.get("status") == "nothing":
        lines.append("🧹 Oʻchiriladigan vaqtinchalik resurs yoʻq.")
    elif cl:
        lines.append(f"⚠️ Vaqtinchalik resurs OʻCHIRILMADI: {cl.get('error', cl.get('status'))} — "
                     f"Railway → production → {state.get('service_name', 'pitr-sinov-…')} → Settings → Delete (+ volume).")
    if run_url:
        lines.append(run_url)
    return "\n".join(lines)[:3900]


# ---------------------------------------------------------------- Railway GraphQL

class Railway:
    """Rasmiy public GraphQL API (backboard.railway.com/graphql/v2). Operatsiyalar Railway CLI bilan bir xil."""

    def __init__(self, token: str, kind: str = "auto"):
        self.token = token
        self.kind = kind  # project | bearer | auto
        if kind == "auto":
            self.kind = "project"
            try:
                self.gql("query { projectToken { projectId environmentId } }")
            except RailwayError:
                self.kind = "bearer"

    def gql(self, query: str, variables: dict | None = None) -> dict:
        headers = {"Content-Type": "application/json", "User-Agent": "yuzplus-restore-check"}
        if self.kind == "project":
            headers["Project-Access-Token"] = self.token
        else:
            headers["Authorization"] = f"Bearer {self.token}"
        body = json.dumps({"query": query, "variables": variables or {}}).encode()
        req = urllib.request.Request(API_URL, data=body, headers=headers, method="POST")
        try:
            # API_URL — oʻzgarmas https manzil (Railway GraphQL)
            with urllib.request.urlopen(req, timeout=60) as resp:  # nosemgrep: python.lang.security.audit.dynamic-urllib-use-detected.dynamic-urllib-use-detected
                data = json.loads(resp.read())
        except urllib.error.HTTPError as e:
            raise RailwayError(f"Railway API HTTP {e.code}") from None
        except urllib.error.URLError as e:
            raise RailwayError(f"Railway API tarmoq xatosi: {e.reason}") from None
        if data.get("errors"):
            msgs = "; ".join(str(err.get("message", ""))[:200] for err in data["errors"])
            raise RailwayError(f"Railway API: {msgs}")
        return data["data"]

    # --- o'qish
    def project_token_scope(self) -> tuple[str, str] | None:
        if self.kind != "project":
            return None
        d = self.gql("query { projectToken { projectId environmentId } }")["projectToken"]
        return d["projectId"], d["environmentId"]

    def project(self, project_id: str) -> dict:
        return self.gql(
            """query Project($id: String!) { project(id: $id) { id name
                 environments { edges { node { id name } } }
                 services { edges { node { id name } } } } }""", {"id": project_id})["project"]

    def services(self, project_id: str) -> dict[str, str]:
        """{id: name}"""
        return {e["node"]["id"]: e["node"]["name"] for e in self.project(project_id)["services"]["edges"]}

    def volume_instances(self, project_id: str, environment_id: str) -> list[dict]:
        d = self.gql(
            """query EnvironmentInstances($environmentId: String!, $projectId: String!) {
                 environment(id: $environmentId, projectId: $projectId) {
                   volumeInstances(first: 100) { edges { node { id serviceId volume { id name } } } } } }""",
            {"environmentId": environment_id, "projectId": project_id})
        return [e["node"] for e in d["environment"]["volumeInstances"]["edges"]]

    def variables(self, project_id: str, environment_id: str, service_id: str) -> dict:
        return self.gql(
            """query Vars($projectId: String!, $environmentId: String!, $serviceId: String!) {
                 variables(projectId: $projectId, environmentId: $environmentId, serviceId: $serviceId) }""",
            {"projectId": project_id, "environmentId": environment_id, "serviceId": service_id})["variables"] or {}

    def workflow_status(self, workflow_id: str) -> tuple[str, str | None]:
        d = self.gql("query W($id: String!) { workflowStatus(workflowId: $id) { status error } }",
                     {"id": workflow_id})["workflowStatus"]
        return str(d.get("status") or ""), d.get("error")

    def latest_deployment_status(self, service_id: str, environment_id: str) -> str | None:
        d = self.gql(
            """query D($input: DeploymentListInput!) { deployments(input: $input, first: 1) {
                 edges { node { id status } } } }""",
            {"input": {"serviceId": service_id, "environmentId": environment_id}})
        edges = d["deployments"]["edges"]
        return edges[0]["node"]["status"] if edges else None

    def tcp_proxies(self, service_id: str, environment_id: str) -> list[dict]:
        return self.gql(
            """query T($environmentId: String!, $serviceId: String!) {
                 tcpProxies(environmentId: $environmentId, serviceId: $serviceId) { id domain proxyPort applicationPort } }""",
            {"environmentId": environment_id, "serviceId": service_id})["tcpProxies"]

    # --- yozish (faqat vaqtinchalik xizmatga; restore — yangi xizmat yaratadi)
    def pitr_restore(self, volume_instance_id: str, target_iso: str, name: str) -> str:
        d = self.gql(
            """mutation R($volumeInstanceId: String!, $targetTimestamp: DateTime!, $newServiceName: String) {
                 volumeInstancePITRRestore(volumeInstanceId: $volumeInstanceId, targetTimestamp: $targetTimestamp,
                   newServiceName: $newServiceName) { workflowId } }""",
            {"volumeInstanceId": volume_instance_id, "targetTimestamp": target_iso, "newServiceName": name})
        return d["volumeInstancePITRRestore"]["workflowId"]

    def tcp_proxy_create(self, service_id: str, environment_id: str) -> dict:
        return self.gql(
            """mutation P($input: TCPProxyCreateInput!) { tcpProxyCreate(input: $input) { id domain proxyPort } }""",
            {"input": {"serviceId": service_id, "environmentId": environment_id, "applicationPort": 5432}})["tcpProxyCreate"]

    def service_delete(self, service_id: str, environment_id: str) -> None:
        self.gql("mutation S($environmentId: String!, $serviceId: String!) { serviceDelete(environmentId: $environmentId, id: $serviceId) }",
                 {"environmentId": environment_id, "serviceId": service_id})

    def volume_delete(self, volume_id: str) -> None:
        self.gql("mutation V($id: String!) { volumeDelete(volumeId: $id) }", {"id": volume_id})


# ---------------------------------------------------------------- psql (faqat o'qish)

def mask(value: str | None) -> None:
    if value and os.environ.get("GITHUB_ACTIONS") == "true":
        print(f"::add-mask::{value}", flush=True)


def conn_env(url: str) -> dict[str, str]:
    """postgresql://user:pass@host:port/db → libpq PG* o'zgaruvchilari (URL argv'ga va logga tushmaydi)."""
    u = urllib.parse.urlsplit(url)
    if u.scheme not in ("postgres", "postgresql") or not u.hostname:
        raise RuntimeError("baza manzili notoʻgʻri koʻrinishda")
    for part in (u.password, u.hostname, u.username, url):
        mask(urllib.parse.unquote(part) if part else part)
    return {
        "PGHOST": u.hostname,
        "PGPORT": str(u.port or 5432),
        "PGUSER": urllib.parse.unquote(u.username or ""),
        "PGPASSWORD": urllib.parse.unquote(u.password or ""),
        "PGDATABASE": (u.path or "/").lstrip("/") or "postgres",
        "PGCONNECT_TIMEOUT": "10",
        "PGSSLMODE": os.environ.get("PGSSLMODE", "prefer"),
        # asl baza: har qanday yozish urinishini server rad etadi
        "PGOPTIONS": "-c default_transaction_read_only=on -c statement_timeout=120000",
    }


def read_metrics(env: dict[str, str]) -> dict:
    sql = "BEGIN TRANSACTION READ ONLY;\n" + METRICS_SQL + "COMMIT;\n"
    full_env = {k: v for k, v in os.environ.items() if not k.startswith("PG")}
    full_env.update(env)
    out = subprocess.run(["psql", "-X", "-q", "-t", "-A", "-v", "ON_ERROR_STOP=1"], input=sql, env=full_env,
                         capture_output=True, text=True, timeout=300)
    if out.returncode != 0:
        raise RuntimeError("psql: " + out.stderr.strip()[-300:])
    line = next((ln for ln in out.stdout.splitlines() if ln.strip().startswith("{")), None)
    if not line:
        raise RuntimeError("psql: natija boʻsh")
    return json.loads(line)


def wait_sql_ready(env: dict[str, str], deadline: float) -> None:
    full_env = {k: v for k, v in os.environ.items() if not k.startswith("PG")}
    full_env.update(env)
    last = ""
    while time.time() < deadline:
        out = subprocess.run(["psql", "-X", "-q", "-t", "-A", "-c", "SELECT pg_is_in_recovery()"], env=full_env,
                             capture_output=True, text=True, timeout=60)
        if out.returncode == 0 and out.stdout.strip() == "f":
            return
        last = out.stderr.strip()[-200:] or out.stdout.strip()
        time.sleep(15)
    raise RuntimeError("tiklangan baza vaqtida tayyor boʻlmadi: " + last)


# ---------------------------------------------------------------- holat fayli

def state_path() -> Path:
    p = Path(os.environ.get("STATE_DIR", ".restore-check"))
    p.mkdir(parents=True, exist_ok=True)
    return p / "state.json"


def load_state() -> dict:
    p = state_path()
    return json.loads(p.read_text()) if p.exists() else {}


def save_state(state: dict) -> None:
    state_path().write_text(json.dumps(state, ensure_ascii=False, indent=1))


# ---------------------------------------------------------------- konfiguratsiya

@dataclass
class Config:
    project_id: str
    environment_id: str
    pg_service_id: str
    backend_service_id: str


def resolve_config(rw: Railway) -> Config:
    scope = rw.project_token_scope()
    project_id = os.environ.get("RAILWAY_PROJECT_ID") or (scope[0] if scope else "")
    if not project_id:
        raise RuntimeError("RAILWAY_PROJECT_ID berilmagan (workspace token uchun majburiy)")
    proj = rw.project(project_id)
    env_id = os.environ.get("RAILWAY_ENVIRONMENT_ID") or (scope[1] if scope else "")
    if not env_id:
        want = os.environ.get("RAILWAY_ENVIRONMENT_NAME", "production")
        env_id = next((e["node"]["id"] for e in proj["environments"]["edges"] if e["node"]["name"] == want), "")
    services = {e["node"]["name"]: e["node"]["id"] for e in proj["services"]["edges"]}
    pg = os.environ.get("RAILWAY_PG_SERVICE_ID") or services.get(os.environ.get("RAILWAY_PG_SERVICE_NAME", "Postgres"), "")
    be = os.environ.get("RAILWAY_BACKEND_SERVICE_ID") or services.get(
        os.environ.get("RAILWAY_BACKEND_SERVICE_NAME", "medix-backend"), "")
    if not (env_id and pg and be):
        raise RuntimeError("Railway muhit/Postgres/backend xizmati topilmadi (RAILWAY_* sozlamalarini tekshiring)")
    if pg == be:
        raise SafetyError("Postgres va backend id bir xil — sozlama xato")
    return Config(project_id, env_id, pg, be)


# ---------------------------------------------------------------- buyruqlar

def cmd_run(rw_factory=Railway, now=None, sleep=time.sleep) -> int:
    token = os.environ.get("RAILWAY_RESTORE_TOKEN", "")
    state: dict = {"status": "started"}
    if not token:
        print("RAILWAY_RESTORE_TOKEN berilmagan — token kutilmoqda, sinov oʻtkazilmadi.")
        save_state({"status": "token_missing"})
        return 0
    mask(token)
    try:
        rw = rw_factory(token, os.environ.get("RAILWAY_TOKEN_KIND", "auto"))
        cfg = resolve_config(rw)
        pre = rw.services(cfg.project_id)
        vols = rw.volume_instances(cfg.project_id, cfg.environment_id)
        state.update(project_id=cfg.project_id, environment_id=cfg.environment_id,
                     protected_ids=[cfg.pg_service_id, cfg.backend_service_id],
                     pre_existing_ids=sorted(pre), pre_volume_ids=sorted(v["volume"]["id"] for v in vols))
        pg_vi = next((v["id"] for v in vols if v["serviceId"] == cfg.pg_service_id), None)
        if not pg_vi:
            raise RuntimeError("production Postgres volume instance topilmadi")
        t0 = now() if now else dt.datetime.now(dt.timezone.utc)
        # eng yangi tiklanadigan nuqta real vaqtdan ~1 daqiqa orqada — 3 daqiqa oldingi holat
        target = (t0 - dt.timedelta(minutes=3)).replace(microsecond=0)
        target_iso = target.strftime("%Y-%m-%dT%H:%M:%SZ")
        name = new_service_name(t0)
        if name in pre.values():
            raise SafetyError(f"«{name}» nomli xizmat allaqachon bor — sinov boshlanmadi")
        state.update(service_name=name, target=target_iso, started_at=t0.isoformat())
        save_state(state)
        print(f"PITR → yangi xizmat {name}, nishon {target_iso}")
        wf = rw.pitr_restore(pg_vi, target_iso, name)
        state["workflow_id"] = wf
        save_state(state)

        timeout_min = int(os.environ.get("RESTORE_TIMEOUT_MIN", "45"))
        deadline = time.time() + timeout_min * 60
        svc_id = None
        while time.time() < deadline:
            st, err = rw.workflow_status(wf)
            low = st.lower()
            if svc_id is None:
                svc_id = next((i for i, n in rw.services(cfg.project_id).items() if n == name and i not in pre), None)
                if svc_id:
                    assert_safe_target(svc_id, name, set(state["protected_ids"]), set(pre))
                    state["service_id"] = svc_id
                    save_state(state)
            if any(x in low for x in ("error", "fail", "cancel")):
                raise RuntimeError(f"Railway tiklash jarayoni: {st} {err or ''}".strip())
            if any(x in low for x in ("complete", "success", "succeeded", "done")):
                if svc_id:
                    break
                raise RuntimeError(f"tiklash tugadi, lekin «{name}» xizmati topilmadi")
            sleep(15)
        else:
            raise RuntimeError(f"tiklash {timeout_min} daqiqada tugamadi")
        print(f"Tiklash jarayoni tugadi, xizmat yaratildi ({name})")

        while time.time() < deadline:
            ds = (rw.latest_deployment_status(svc_id, cfg.environment_id) or "").upper()
            if ds == "SUCCESS":
                break
            if ds in ("FAILED", "CRASHED", "REMOVED"):
                raise RuntimeError(f"vaqtinchalik xizmat deploy holati: {ds}")
            sleep(15)
        else:
            raise RuntimeError("vaqtinchalik xizmat deploy vaqtida tugamadi")

        assert_safe_target(svc_id, name, set(state["protected_ids"]), set(pre))
        proxies = rw.tcp_proxies(svc_id, cfg.environment_id) or [rw.tcp_proxy_create(svc_id, cfg.environment_id)]
        restored_url = restored_db_url(rw, cfg, svc_id, proxies[0], deadline, sleep)
        r_env = conn_env(restored_url)
        wait_sql_ready(r_env, deadline)
        t1 = dt.datetime.now(dt.timezone.utc)
        state["rto_min"] = round((t1 - t0).total_seconds() / 60, 1)
        print(f"Tiklangan baza tayyor: {state['rto_min']} daqiqa")

        restored = read_metrics(r_env)
        original = None
        orig_vars = rw.variables(cfg.project_id, cfg.environment_id, cfg.pg_service_id)
        orig_url = orig_vars.get("DATABASE_PUBLIC_URL")
        state["original_available"] = bool(orig_url)
        if orig_url:
            original = read_metrics(conn_env(orig_url))  # FAQAT O'QISH
        else:
            print("::warning::Asl Postgres’da ochiq (TCP proxy) manzil yoʻq — solishtirish oʻtkazildi")
        cmp = compare_metrics(original, restored, target_iso)
        state["comparison"] = {"status": cmp.status, "rows": cmp.rows, "writes_after_target": cmp.writes_after_target}
        state["status"] = "done"
        save_state(state)
        print(f"Solishtirish: {cmp.status}")
        log_comparison(cmp)
        return 0 if cmp.status != "FAIL" else 1
    except Exception as e:  # noqa: BLE001 — har qanday xato egasiga yetib borsin
        state["status"] = "error"
        state["error"] = str(e)[:500]
        save_state(state)
        print(f"::error::{state['error']}")
        return 1


def restored_db_url(rw: Railway, cfg: Config, svc_id: str, proxy: dict, deadline: float, sleep) -> str:
    """Tiklangan xizmatning ochiq manzili (TCP proxy orqali). O'zgaruvchilar tayyor bo'lishini kutadi."""
    while time.time() < deadline:
        v = rw.variables(cfg.project_id, cfg.environment_id, svc_id)
        for k in ("PGPASSWORD", "POSTGRES_PASSWORD"):
            mask(v.get(k))
        url = v.get("DATABASE_PUBLIC_URL")
        if url and proxy.get("domain") and proxy["domain"] in url:
            return url
        user = v.get("PGUSER") or v.get("POSTGRES_USER")
        pw = v.get("PGPASSWORD") or v.get("POSTGRES_PASSWORD")
        db = v.get("PGDATABASE") or v.get("POSTGRES_DB") or "railway"
        if user and pw and proxy.get("domain") and proxy.get("proxyPort"):
            return (f"postgresql://{urllib.parse.quote(user)}:{urllib.parse.quote(pw)}@"
                    f"{proxy['domain']}:{proxy['proxyPort']}/{urllib.parse.quote(db)}")
        sleep(10)
        proxy = (rw.tcp_proxies(svc_id, cfg.environment_id) or [proxy])[0]
    raise RuntimeError("tiklangan xizmatning ochiq manzili (TCP proxy) tayyor boʻlmadi")


def cmd_cleanup(rw_factory=Railway, sleep=time.sleep) -> int:
    state = load_state()
    token = os.environ.get("RAILWAY_RESTORE_TOKEN", "")
    if state.get("status") in (None, "token_missing") or not state.get("service_name") or not token:
        print("Oʻchiriladigan vaqtinchalik resurs yoʻq.")
        return 0
    mask(token)
    name = state["service_name"]
    try:
        rw = rw_factory(token, os.environ.get("RAILWAY_TOKEN_KIND", "auto"))
        project_id, env_id = state["project_id"], state["environment_id"]
        protected, pre = set(state["protected_ids"]), set(state["pre_existing_ids"])
        current = rw.services(project_id)
        svc_id = state.get("service_id") or next(
            (i for i, n in current.items() if n == name and i not in pre), None)
        # tiklash so'ralgan, lekin xizmat hali ko'rinmagan (masalan, vaqt tugadi) — paydo bo'lishini biroz kutamiz
        wait_until = time.time() + int(os.environ.get("CLEANUP_WAIT_MIN", "10")) * 60
        while not svc_id and state.get("workflow_id") and time.time() < wait_until:
            sleep(20)
            current = rw.services(project_id)
            svc_id = next((i for i, n in current.items() if n == name and i not in pre), None)
        if not svc_id or svc_id not in current:
            state["cleanup"] = {"status": "nothing"}
            save_state(state)
            print("Vaqtinchalik xizmat topilmadi (yaratilmagan yoki allaqachon oʻchirilgan).")
            return 0
        assert_safe_target(svc_id, current[svc_id], protected, pre)
        if current[svc_id] != name:
            raise SafetyError("xizmat nomi sinov nomiga mos emas — to'xtatildi")
        vols = [v for v in rw.volume_instances(project_id, env_id) if v["serviceId"] == svc_id]
        for v in vols:
            assert_safe_volume(v["volume"]["id"], v["serviceId"], svc_id, set(state.get("pre_volume_ids", [])))
        rw.service_delete(svc_id, env_id)
        errors = []
        for v in vols:
            try:
                rw.volume_delete(v["volume"]["id"])
            except RailwayError as e:
                if "not found" not in str(e).lower():
                    errors.append(str(e))
        if svc_id in rw.services(project_id):
            errors.append("xizmat oʻchirilgandan keyin ham roʻyxatda")
        state["cleanup"] = {"status": "deleted"} if not errors else {"status": "partial", "error": "; ".join(errors)[:300]}
        save_state(state)
        print("Vaqtinchalik resurs oʻchirildi." if not errors else "::error::Oʻchirish chala: " + "; ".join(errors))
        return 0 if not errors else 1
    except Exception as e:  # noqa: BLE001
        state["cleanup"] = {"status": "error", "error": str(e)[:300]}
        save_state(state)
        print(f"::error::Oʻchirish: {str(e)[:300]}")
        return 1


def cmd_notify() -> int:
    state = load_state() or {"status": "error", "error": "holat fayli yoʻq (sinov boshlanmadi)"}
    text = build_message(state)
    token, chat = os.environ.get("TELEGRAM_BOT_TOKEN", ""), os.environ.get("TELEGRAM_CHAT_ID", "")
    if not token or not chat:
        print("Telegram sirlari berilmagan — xabar yuborilmadi.")
        return 0
    mask(token)
    data = urllib.parse.urlencode({"chat_id": chat, "text": text, "disable_web_page_preview": "true"}).encode()
    try:
        # manzil oʻzgarmas https (Telegram Bot API), faqat token qoʻshiladi
        with urllib.request.urlopen(f"https://api.telegram.org/bot{token}/sendMessage", data=data, timeout=30):  # nosemgrep: python.lang.security.audit.dynamic-urllib-use-detected.dynamic-urllib-use-detected
            pass
    except urllib.error.URLError as e:
        print(f"::warning::Telegram xabari yuborilmadi ({getattr(e, 'code', '') or 'tarmoq'})")
        return 0
    print("Telegram xabari yuborildi.")
    return 0


def main(argv: list[str]) -> int:
    cmd = argv[1] if len(argv) > 1 else ""
    if cmd == "run":
        return cmd_run()
    if cmd == "cleanup":
        return cmd_cleanup()
    if cmd == "notify":
        return cmd_notify()
    print("foydalanish: monthly_restore_check.py run|cleanup|notify", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
