"""Top-toza start mashqi: faqat VAQTINCHALIK boʻsh baza va backend (ichki tarmoq). Production’da ishlatilmaydi.
Env: BAZA (postgres url), BACK (backend ichki xosti), LOGIN, PAROL (vaqtinchalik bootstrap). Parol va sirlar chop etilmaydi."""
import base64, hashlib, hmac, json, os, struct, time, urllib.request, urllib.error
import psycopg
B = f"http://{os.environ['BACK']}:8080"
def say(*a): print(time.strftime("[%H:%M:%S]", time.gmtime(time.time() + 18000)), *a, flush=True)
def q(s):
    with psycopg.connect(os.environ["BAZA"], autocommit=True) as c:
        c.execute("SET default_transaction_read_only=on"); return c.execute(s).fetchone()[0]
class Mijoz:
    def __init__(self): self.ck = {}
    def call(self, m, path, body=None, ok=(200, 201, 204)):
        h = {"Content-Type": "application/json", "Accept": "application/json", "Cookie": "; ".join(f"{k}={v}" for k, v in self.ck.items())}
        if self.ck.get("XSRF-TOKEN"): h["X-XSRF-TOKEN"] = self.ck["XSRF-TOKEN"]
        r = urllib.request.Request(B + path, method=m, headers=h, data=None if body is None else json.dumps(body).encode())
        try: x = urllib.request.urlopen(r, timeout=300)  # nosemgrep: dynamic-urllib-use-detected — ichki mashq bazasi, manzil doim http://
        except urllib.error.HTTPError as e: x = e
        for c in x.headers.get_all("Set-Cookie") or []:
            k, v = c.split(";")[0].split("=", 1); self.ck[k] = v
        t = x.read().decode() or "null"
        if x.status not in ok: raise SystemExit(f"XATO {m} {path}: {x.status} {t[:300]}")
        return json.loads(t) if t[:1] in "[{n" else t
def totp(s):
    k = base64.b32decode(s + "=" * (-len(s) % 8)); h = hmac.new(k, struct.pack(">Q", int(time.time()) // 30), hashlib.sha1).digest()
    o = h[-1] & 15; return f"{(struct.unpack('>I', h[o:o+4])[0] & 0x7fffffff) % 10**6:06d}"
say("kutyapman: backend")
while True:
    try:
        if "UP" in urllib.request.urlopen(B + "/actuator/health", timeout=5).read().decode(): break  # nosemgrep: dynamic-urllib-use-detected
    except Exception: pass
    time.sleep(3)
say("BACKEND SOGʻLOM")
for n, s, k in [("P", "SELECT max(version::int) FROM platform.flyway_history WHERE success", 28), ("V", "SELECT max(version::int) FROM public.flyway_schema_history WHERE success", 207),
        ("xodim", "SELECT count(*) FROM public.employee", 0), ("aʼzolik", "SELECT count(*) FROM platform.membership", 0), ("super admin", "SELECT count(*) FROM platform.platform_admin", 1),
        ("texnik 1-kompaniya", "SELECT technical FROM platform.company WHERE id=1", True), ("kompaniyalar", "SELECT count(*) FROM platform.company", 1)]:
    v = q(s); say("OK" if v == k else "FARQ", n, v)
a = Mijoz(); a.call("GET", "/api/auth/csrf")
r = a.call("POST", "/api/platform/login", {"login": os.environ["LOGIN"], "password": os.environ["PAROL"]}); say("super admin 1-kirish:", r["status"])
r = a.call("POST", "/api/platform/totp/confirm", {"code": totp(r["secret"])}); say("telefon kodi tasdiqlandi:", r["status"])
a.call("GET", "/api/auth/csrf")
l = a.call("GET", "/api/platform/companies?size=100"); say("kompaniyalar roʻyxati (boʻsh boʻlsin):", len(l if isinstance(l, list) else l.get("items", l.get("content", l.get("rows", [])))))
t = time.time(); c = a.call("POST", "/api/platform/companies", {"name": "Sinov Farm", "tin": "301234567", "industry": "PHARMA", "directorName": "Sinov Direktor"}); say(f"KOMPANIYA OCHILDI id={c['id']} {time.time()-t:.0f} s")
say("c_0002 migratsiya:", q("SELECT max(version::int) FROM c_0002.flyway_schema_history WHERE success"), "xodim:", q("SELECT count(*) FROM c_0002.employee"), "hujjat:", q("SELECT count(*) FROM c_0002.sales_order"), "public xodim:", q("SELECT count(*) FROM public.employee"))
d = Mijoz(); d.call("GET", "/api/auth/csrf")
m = d.call("POST", "/api/auth/login", {"login": c["directorLogin"], "password": c["temporaryPassword"]}); say("DIREKTOR KIRDI, parol almashtirish soʻraldi:", m.get("mustChangePassword"))
say("HAMMASI TUGADI"); time.sleep(7200)
