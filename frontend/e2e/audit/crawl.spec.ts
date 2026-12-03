import { test, type Browser, type Page } from "@playwright/test";
import { appendFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";

/**
 * TUNGI AUDIT (04.12.2026) — faqat audit branch'ida. Har rol bilan kirib, menyudagi va topilgan barcha sahifalarni ochadi,
 * kontentdagi tugma/havola/tab/filtr/combobox'larni XAVFSIZ bosadi va natijani `AUDIT_JSON` qatorlari sifatida logga chiqaradi.
 * Xavfsizlik: /api/ ga GET/HEAD dan boshqa har qanday soʻrov (login'dan tashqari) brauzerda bloklanadi — server holati oʻzgarmaydi.
 * Qaytarib boʻlmaydigan nomli tugmalar (oʻchirish, oʻtkazish, tasdiqlash, toʻlov, saqlash …) umuman bosilmaydi — faqat qayd.
 */
test.describe.configure({ mode: "serial" });

const OUT = process.env.AUDIT_OUT ?? "/tmp/audit";
const STATE = `${OUT}/state.json`;
const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const PASSWORD = "Rol-parol-2026";
const MAX_CLICKS_PER_PAGE = Number(process.env.AUDIT_MAX_CLICKS ?? 45);
const MAX_PAGES_PER_ROLE = 80;

type User = { login: string; password: string; role: string };
const USERS: User[] = [
  { login: process.env.E2E_CEO_LOGIN ?? "ceo", password: "Yangi-CEO-parol-2026", role: "CEO (Direktor, bootstrap)" },
  { login: "director.1", password: PASSWORD, role: "Direktor" },
  { login: "admin.1", password: PASSWORD, role: "Bosh administrator" },
  { login: "manager.1", password: PASSWORD, role: "Filial rahbari" },
  { login: "operator.1", password: "Operator-parol-2026", role: "Operator" },
  { login: "keeper.1", password: PASSWORD, role: "Ombor mudiri" },
  { login: "picker.1", password: PASSWORD, role: "Yigʻuvchi" },
  { login: "marker.1", password: PASSWORD, role: "Markirovkachi" },
  { login: "cashier.1", password: PASSWORD, role: "Kassir" },
  { login: "accountant.1", password: PASSWORD, role: "Buxgalter" },
  { login: "buyer.1", password: PASSWORD, role: "Xarid (Taʼminotchi)" },
  { login: "driver.1", password: PASSWORD, role: "Haydovchi (veb)" },
];

type State = { deep: string[]; allPages: string[] };
function loadState(): State {
  if (!existsSync(STATE)) return { deep: [], allPages: [] };
  return JSON.parse(readFileSync(STATE, "utf8")) as State;
}
function saveState(s: State) {
  writeFileSync(STATE, JSON.stringify(s));
}
function emit(kind: string, data: Record<string, unknown>) {
  const line = `AUDIT_JSON ${JSON.stringify({ kind, ...data })}`;
  console.log(line);
  appendFileSync(`${OUT}/audit.jsonl`, `${line}\n`);
}

/** /orders/123 → /orders/:id ; uuid ham. */
function pattern(path: string) {
  return path
    .split("?")[0]
    .replace(/\/[0-9a-f]{8}-[0-9a-f-]{27,}/gi, "/:id")
    .replace(/\/\d+(?=\/|$)/g, "/:id")
    .replace(/\/[A-Z]{2,}-[A-Z]{2,}-\d+/g, "/:no");
}

const norm = (s: string) =>
  s
    .replace(/[ʻʼ'`‘’]/g, "'")
    .toLowerCase()
    .trim();

const DANGER =
  /o'zbek|ўзбек|рус|english|qorong'i|yorug'|mavzu|o'chir|o'tkaz|tasdiql|to'lov qil|to'la\b|to'lash|saqla|yubor|rad et|bekor qil|arxiv|qabul qil|qabul|yakunla|boshla|olindi|qayta och|tikla|biriktir|jo'nat|reysga|yetkazildi|yetkaz|import|yuklash|^yukla|parol|blokla|faollashtir|o'chirib|yoqish|chiqish|chiqar|qaytar|hisobdan|ro'yxatdan o't|kiritish|tuzatish|tasdiq|imzola|almashtir|bog'la|uzish|band qil|zaxirala|qo'llash|o'rnat|nusxa ko'chir|tozala|hammasini|yangila$|sinxron/;
const NEW = /^yangi|qo'sh|yarat|\+/;
const EXPORT = /eksport|excel|xlsx|csv|yuklab ol|pdf/;
const PRINT = /chop/;
const CRASH = ["Application error", "Unhandled Runtime Error", "Maʼlumot yuklanmadi", "Something went wrong", "Xatolik yuz berdi"];
const DENIED = ["Ruxsat yoʻq", "Ruxsat yo'q"];

type El = {
  id: number;
  kind: string;
  name: string;
  key: string;
  disabled: boolean;
  disabledWhy: string;
  href: string;
  row: number;
};

/** Kontentdagi (topbar va sidebar emas) koʻrinadigan interaktiv elementlarni topadi va `data-audit-id` bilan belgilaydi. */
async function discover(page: Page): Promise<El[]> {
  return page.evaluate(() => {
    const root = document.querySelector("[data-app-content]") ?? document.body;
    const sel =
      'button, a[href], [role="tab"], [role="combobox"], [role="button"], [role="switch"], [role="checkbox"], input[type="search"], input[type="checkbox"], select, input[placeholder]';
    const nodes = Array.from(root.querySelectorAll<HTMLElement>(sel)).filter((el) => {
      if (el.closest("header")) return false;
      if (el.closest('nav[aria-label="Asosiy menyu"]')) return false;
      const r = el.getBoundingClientRect();
      const st = getComputedStyle(el);
      return r.width > 0 && r.height > 0 && st.visibility !== "hidden" && st.display !== "none";
    });
    const seen = new Map<string, number>();
    return nodes.map((el, id) => {
      el.setAttribute("data-audit-id", String(id));
      const role = el.getAttribute("role");
      const tag = el.tagName.toLowerCase();
      const type = (el.getAttribute("type") ?? "").toLowerCase();
      const kind =
        role === "tab"
          ? "tab"
          : role === "combobox" || tag === "select"
            ? "combobox"
            : role === "switch"
              ? "switch"
              : role === "checkbox" || type === "checkbox"
                ? "checkbox"
                : tag === "input"
                  ? "input"
                  : tag === "a"
                    ? "link"
                    : "button";
      const label =
        el.getAttribute("aria-label") ||
        (el.getAttribute("aria-labelledby")
          ? (document.getElementById(el.getAttribute("aria-labelledby")!.split(" ")[0])?.textContent ?? "")
          : "") ||
        (el.textContent ?? "").replace(/\s+/g, " ").trim() ||
        el.getAttribute("title") ||
        el.getAttribute("placeholder") ||
        (el as HTMLInputElement).name ||
        "";
      const name = label.slice(0, 80);
      const rowEl = el.closest('tbody tr, [role="row"], article, li');
      let row = -1;
      if (rowEl && rowEl.parentElement) {
        row = Array.from(rowEl.parentElement.children).indexOf(rowEl);
      }
      const k = `${kind}|${name}`;
      const occ = seen.get(k) ?? 0;
      seen.set(k, occ + 1);
      const disabled = (el as HTMLButtonElement).disabled === true || el.getAttribute("aria-disabled") === "true";
      const disabledWhy = disabled ? (el.getAttribute("title") ?? el.closest("[title]")?.getAttribute("title") ?? "") : "";
      return {
        id,
        kind,
        name,
        key: `${k}|${occ}`,
        disabled,
        disabledWhy,
        href: tag === "a" ? (el.getAttribute("href") ?? "") : "",
        row,
      };
    });
  });
}

/** Koʻrinadigan matnda tarjima qilinmagan kalit (masalan `orders.status.new`) bormi. */
async function rawKeys(page: Page): Promise<string[]> {
  return page.evaluate(() => {
    const root = document.querySelector("[data-app-content]") ?? document.body;
    const re = /^[a-z][A-Za-z]*(\.[a-z][A-Za-z_]*[A-Za-z])+$/;
    const out = new Set<string>();
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    let n: Node | null;
    while ((n = walker.nextNode())) {
      const t = (n.textContent ?? "").trim();
      if (t.length > 3 && t.length < 80 && re.test(t) && t !== "kk.oo.yyyy" && !/\.(pdf|xlsx|csv|png|jpg|uz|com|ru)$/.test(t)) out.add(t);
    }
    root.querySelectorAll("[aria-label],[placeholder],[title]").forEach((el) => {
      for (const a of ["aria-label", "placeholder", "title"]) {
        const v = el.getAttribute(a);
        if (v && re.test(v) && v !== "kk.oo.yyyy") out.add(`@${a}=${v}`);
      }
    });
    return [...out].slice(0, 10);
  });
}

type Net = {
  api: { method: string; path: string; status: number; ms: number }[];
  errors: string[];
  blocked: string[];
  console: string[];
  pageErrors: string[];
  downloads: string[];
  popups: string[];
};
const newNet = (): Net => ({ api: [], errors: [], blocked: [], console: [], pageErrors: [], downloads: [], popups: [] });

async function setup(page: Page, net: { cur: Net }) {
  await page.addInitScript(() => {
    const w = window as unknown as { __auditMut: number; __auditPrint: number };
    w.__auditMut = 0;
    w.__auditPrint = 0;
    window.print = () => {
      w.__auditPrint += 1;
    };
    const start = () =>
      new MutationObserver((m) => {
        w.__auditMut += m.length;
      }).observe(document.documentElement, { subtree: true, childList: true, attributes: true, characterData: true });
    if (document.documentElement) start();
    else document.addEventListener("DOMContentLoaded", start);
  });
  await page.route("**/api/**", async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    const m = req.method();
    if (m === "GET" || m === "HEAD" || m === "OPTIONS" || url.pathname === "/api/auth/login") return route.continue();
    net.cur.blocked.push(`${m} ${pattern(url.pathname)}`);
    return route.abort("blockedbyclient");
  });
  page.on("requestfinished", async (req) => {
    const url = new URL(req.url());
    if (!url.pathname.startsWith("/api/") || url.pathname.endsWith("/stream")) return;
    const res = await req.response().catch(() => null);
    if (!res) return;
    const t = req.timing();
    const ms = Math.round(t.responseEnd >= 0 ? t.responseEnd : -1);
    net.cur.api.push({ method: req.method(), path: pattern(url.pathname), status: res.status(), ms });
    if (res.status() >= 400 && res.status() !== 401) {
      let body = "";
      try {
        body = (await res.text()).slice(0, 160);
      } catch {
        /* */
      }
      net.cur.errors.push(`${req.method()} ${url.pathname}${url.search.slice(0, 60)} → ${res.status()} ${body}`);
    }
  });
  page.on("console", (msg) => {
    if (msg.type() === "error") {
      const t = msg.text();
      if (/blockedbyclient|ERR_BLOCKED_BY_CLIENT|Failed to load resource/.test(t)) return;
      net.cur.console.push(t.slice(0, 200));
    }
  });
  page.on("pageerror", (e) => net.cur.pageErrors.push(e.message.slice(0, 200)));
  page.on("download", (d) => net.cur.downloads.push(d.suggestedFilename()));
  page.on("popup", async (p) => {
    net.cur.popups.push(p.url());
    await p.close().catch(() => undefined);
  });
}

async function login(page: Page, u: User): Promise<string> {
  await page.context().clearCookies();
  await page.goto("/login");
  await page.getByLabel(/^Login\s*\*?$/).fill(u.login);
  await page.getByLabel(/^Parol\s*\*?$/).fill(u.password);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  try {
    await page.waitForURL((url) => !url.pathname.startsWith("/login"), { timeout: 15_000 });
  } catch {
    const msg =
      (await page
        .locator("[role=alert]")
        .first()
        .textContent()
        .catch(() => "")) ?? "";
    return `kirish muvaffaqiyatsiz: ${msg.slice(0, 120)}`;
  }
  if (page.url().includes("/password")) return "parol almashtirish talab qilinmoqda";
  return "";
}

async function crashText(page: Page): Promise<string[]> {
  const out: string[] = [];
  for (const t of [...CRASH, ...DENIED]) {
    if (
      await page
        .getByText(t, { exact: false })
        .first()
        .isVisible()
        .catch(() => false)
    )
      out.push(t);
  }
  return out;
}

async function openPage(page: Page, href: string, net: { cur: Net }) {
  net.cur = newNet();
  const t0 = Date.now();
  let gotoErr = "";
  let status = 0;
  try {
    const r = await page.goto(href, { timeout: 30_000 });
    status = r?.status() ?? 0;
  } catch (e) {
    gotoErr = String(e).slice(0, 150);
  }
  const h1ok = await page
    .getByRole("heading", { level: 1 })
    .first()
    .waitFor({ timeout: 10_000 })
    .then(() => true)
    .catch(() => false);
  const h1ms = Date.now() - t0;
  await page.waitForLoadState("networkidle", { timeout: 8_000 }).catch(() => undefined);
  await page.waitForTimeout(400);
  const idleMs = Date.now() - t0;
  // cheksiz yuklanish: 10 s dan keyin ham spinner/skeleton
  let spinning = false;
  const busy = page.locator('[aria-busy="true"], .animate-pulse, .animate-spin');
  if (
    await busy
      .first()
      .isVisible()
      .catch(() => false)
  ) {
    await page.waitForTimeout(Math.max(0, 10_000 - (Date.now() - t0)));
    spinning = await busy
      .first()
      .isVisible()
      .catch(() => false);
  }
  const h1 = h1ok ? ((await page.getByRole("heading", { level: 1 }).first().textContent()) ?? "").trim() : "";
  return { status, gotoErr, h1ok, h1, h1ms, idleMs, spinning, finalPath: new URL(page.url()).pathname };
}

async function snapshot(page: Page) {
  return page.evaluate(() => {
    const w = window as unknown as { __auditMut: number; __auditPrint: number };
    const dialogs = Array.from(document.querySelectorAll('[role="dialog"], [role="alertdialog"], [role="menu"], [role="listbox"]')).filter(
      (d) => (d as HTMLElement).getBoundingClientRect().height > 0,
    ).length;
    return { mut: w.__auditMut ?? 0, print: w.__auditPrint ?? 0, dialogs, url: location.pathname + location.search };
  });
}

function classify(e: El): "danger" | "new" | "export" | "print" | "safe" {
  const n = norm(e.name);
  if (e.kind === "button" || e.kind === "switch") {
    if (EXPORT.test(n)) return "export";
    if (PRINT.test(n)) return "print";
    if (DANGER.test(n)) return "danger";
    if (NEW.test(n)) return "new";
  }
  if (e.kind === "switch") return "danger";
  if (e.kind === "link") {
    if (EXPORT.test(n)) return "export";
    if (PRINT.test(n)) return "print";
  }
  return "safe";
}

async function closeOverlays(page: Page) {
  for (let i = 0; i < 3; i++) {
    const s = await snapshot(page).catch(() => ({ dialogs: 0 }));
    if (!s.dialogs) return true;
    await page.keyboard.press("Escape").catch(() => undefined);
    await page.waitForTimeout(250);
  }
  // «Bekor qilish»/«Yopish» bilan yopishga urinish (dialog ichida — faqat yopadi)
  const dlg = page.locator('[role="dialog"], [role="alertdialog"]').last();
  for (const nm of ["Yopish", "Bekor qilish", "Orqaga"]) {
    const b = dlg.getByRole("button", { name: nm }).first();
    if (await b.isVisible().catch(() => false)) {
      await b.click().catch(() => undefined);
      await page.waitForTimeout(250);
    }
  }
  const s = await snapshot(page).catch(() => ({ dialogs: 0 }));
  return !s.dialogs;
}

async function clickOne(page: Page, el: El, cls: string, net: { cur: Net }) {
  net.cur = newNet();
  const before = await snapshot(page);
  const loc = page.locator(`[data-audit-id="${el.id}"]`);
  let err = "";
  try {
    if (el.kind === "input") {
      await loc.fill("a", { timeout: 3_000 });
      await page.waitForTimeout(1_200);
    } else if (el.kind === "combobox") {
      await loc.click({ timeout: 3_000 });
      await page.waitForTimeout(400);
      const opts = page.getByRole("option");
      const n = await opts.count();
      if (n > 1) {
        await opts
          .nth(1)
          .click({ timeout: 2_000 })
          .catch(() => undefined);
        await page.waitForTimeout(800);
      }
    } else {
      await loc.click({ timeout: 3_000 });
      await page.waitForTimeout(cls === "export" || cls === "print" ? 1_800 : 900);
    }
  } catch (e) {
    const full = String(e);
    const icp = /(<[^\n]{0,160}?>)[^\n]{0,80}intercepts pointer events/.exec(full);
    const vis = /element is not visible|not stable|outside of the viewport|detached/.exec(full);
    err = `${full.split("\n")[0].slice(0, 90)}${icp ? ` — ustida boshqa element: ${icp[1]}` : ""}${vis ? ` — ${vis[0]}` : ""}`;
  }
  const after = await snapshot(page).catch(() => before);
  const crash = await crashText(page);
  const n = net.cur;
  const effects: string[] = [];
  if (after.url !== before.url) effects.push(`url→${after.url}`);
  if (after.dialogs > before.dialogs) effects.push(`oyna/menyu ochildi(${after.dialogs - before.dialogs})`);
  if (n.downloads.length) effects.push(`fayl:${n.downloads.join(",")}`);
  if (n.popups.length) effects.push(`yangi oyna:${n.popups.map((u) => new URL(u).pathname).join(",")}`);
  if (after.print > before.print) effects.push("chop etish oynasi");
  if (n.api.length) effects.push(`api:${n.api.length}`);
  if (n.blocked.length) effects.push(`bloklangan:${n.blocked.join(",")}`);
  const domChange = after.mut - before.mut;
  if (domChange > 0 && !effects.length) effects.push(`dom:${domChange}`);
  let verdict = "ok";
  const problems: string[] = [];
  if (err) {
    verdict = "warn";
    problems.push(`bosilmadi: ${err}`);
  }
  if (n.pageErrors.length) problems.push(...n.pageErrors.map((e) => `JS: ${e}`));
  if (n.errors.some((e) => / → (5\d\d|403)/.test(e))) problems.push(...n.errors);
  else if (n.errors.length) problems.push(...n.errors.map((e) => `(4xx) ${e}`));
  if (crash.length) problems.push(`ekranda: ${crash.join(", ")}`);
  if (n.pageErrors.length || crash.some((c) => CRASH.includes(c)) || n.errors.some((e) => / → (5\d\d|403)/.test(e))) verdict = "fail";
  else if (!err && !effects.length && domChange === 0) {
    verdict = "warn";
    problems.push("javob yoʻq (hech narsa oʻzgarmadi)");
  } else if (n.errors.length && verdict === "ok") verdict = "warn";
  if (cls === "export" && !n.downloads.length && !n.popups.length && !err) {
    verdict = verdict === "fail" ? "fail" : "warn";
    problems.push("eksport: fayl yuklanmadi");
  }
  if (n.console.length) problems.push(...n.console.slice(0, 3).map((c) => `console: ${c}`));
  const closed = await closeOverlays(page);
  const changed = after.url !== before.url || !closed || el.kind === "combobox" || el.kind === "input";
  if (verdict === "fail") {
    shotN++;
    const f = `shots/${String(shotN).padStart(3, "0")}.png`;
    mkdirSync(`${OUT}/shots`, { recursive: true });
    await page.screenshot({ path: `${OUT}/${f}` }).catch(() => undefined);
    problems.push(`skrinshot: ${f}`);
  }
  return { verdict, effects, problems, changed, err: !!err };
}
let shotN = 0;

async function crawlRole(browser: Browser, u: User, testInfo: { setTimeout: (n: number) => void }) {
  testInfo.setTimeout(150 * 60_000);
  mkdirSync(OUT, { recursive: true });
  const state = loadState();
  const ctx = await browser.newContext({
    baseURL: BASE,
    acceptDownloads: true,
    locale: "uz-UZ",
    timezoneId: "Asia/Tashkent",
    viewport: { width: 1440, height: 900 },
  });
  const page = await ctx.newPage();
  const net = { cur: newNet() };
  await setup(page, net);
  const lerr = await login(page, u);
  if (lerr) {
    emit("login", { role: u.role, login: u.login, ok: false, error: lerr });
    await ctx.close();
    return;
  }
  emit("login", { role: u.role, login: u.login, ok: true });

  const nav = page.getByRole("navigation", { name: "Asosiy menyu" });
  await nav
    .locator("a[href]")
    .first()
    .waitFor({ timeout: 10_000 })
    .catch(() => undefined);
  const menu = [...new Set(await nav.locator("a[href]").evaluateAll((els) => els.map((e) => e.getAttribute("href") ?? "")))].filter(
    Boolean,
  );
  emit("menu", { role: u.role, menu });

  // Topbar elementlari (bir marta): qidiruv, xabarlar, bildirishnomalar, avatar
  await openPage(page, "/", net);
  const header = page.locator("header").first();
  const hb = await header
    .locator("button, a[href]")
    .evaluateAll((els) =>
      els.map((e) =>
        e.getBoundingClientRect().width > 0
          ? (e.getAttribute("aria-label") || e.textContent || "").replace(/\s+/g, " ").trim().slice(0, 60)
          : "",
      ),
    );
  for (const [i, name] of hb.entries()) {
    const n = norm(name);
    if (!n) continue;
    if (/til|language|mavzu|tema|qorong|yorug|filial|o'zbek|рус|ўзбек/.test(n)) {
      emit("click", {
        role: u.role,
        page: "topbar",
        el: name,
        ek: "button",
        verdict: "skip",
        note: "holatni oʻzgartiradi (til/mavzu/filial) — bosilmadi",
      });
      continue;
    }
    const before = await snapshot(page);
    net.cur = newNet();
    let err = "";
    await header
      .locator("button, a[href]")
      .nth(i)
      .click({ timeout: 3_000 })
      .catch((e) => (err = String(e).split("\n")[0].slice(0, 120)));
    await page.waitForTimeout(900);
    const after = await snapshot(page);
    const eff = [
      after.url !== before.url ? `url→${after.url}` : "",
      after.dialogs > before.dialogs ? "oyna ochildi" : "",
      net.cur.api.length ? `api:${net.cur.api.length}` : "",
    ].filter(Boolean);
    const fail = net.cur.pageErrors.length || net.cur.errors.some((e) => / → (5\d\d|403)/.test(e));
    emit("click", {
      role: u.role,
      page: "topbar",
      el: name,
      ek: "button",
      verdict: fail ? "fail" : err || (!eff.length && after.mut === before.mut) ? "warn" : "ok",
      effects: eff,
      problems: [err, ...net.cur.pageErrors, ...net.cur.errors].filter(Boolean),
    });
    await closeOverlays(page);
    await openPage(page, "/", net);
  }

  const queue: string[] = [...menu, "/profile"];
  const seenPat = new Set<string>();
  let pagesDone = 0;
  while (queue.length && pagesDone < MAX_PAGES_PER_ROLE) {
    const href = queue.shift()!;
    const pat = pattern(href);
    if (seenPat.has(pat)) continue;
    seenPat.add(pat);
    pagesDone++;
    const r = await openPage(page, href, net);
    const crash = await crashText(page);
    const keys = await rawKeys(page);
    const loadNet = net.cur;
    let els: El[] = [];
    try {
      els = await discover(page);
    } catch {
      /* */
    }
    // yangi sahifalar (kontentdagi ichki havolalar)
    for (const e of els) {
      if (e.kind !== "link" || !e.href.startsWith("/") || e.href.startsWith("/api") || e.row > 0) continue;
      if (!seenPat.has(pattern(e.href)) && !queue.some((q) => pattern(q) === pattern(e.href))) queue.push(e.href);
    }
    const slowApi = [...loadNet.api].sort((a, b) => b.ms - a.ms).slice(0, 5);
    const pageVerdict =
      r.gotoErr ||
      loadNet.pageErrors.length ||
      crash.some((c) => CRASH.includes(c)) ||
      loadNet.errors.some((e) => / → (5\d\d|403)/.test(e)) ||
      !r.h1ok
        ? "fail"
        : r.spinning || keys.length || crash.length || loadNet.errors.length || loadNet.console.length
          ? "warn"
          : "ok";
    const deep = !state.deep.includes(pat);
    const inventory = els.map((e) => ({
      k: e.kind,
      n: e.name,
      d: e.disabled || undefined,
      why: e.disabledWhy || undefined,
      c: classify(e),
      r: e.row > 0 ? e.row : undefined,
    }));
    const danger = inventory.filter((e) => e.c === "danger" && !e.r);
    emit("page", {
      role: u.role,
      page: href,
      pattern: pat,
      inMenu: menu.includes(href),
      verdict: pageVerdict,
      h1: r.h1,
      finalPath: r.finalPath,
      h1ms: r.h1ms,
      idleMs: r.idleMs,
      spinning: r.spinning,
      crash,
      rawKeys: keys,
      apiErrors: loadNet.errors,
      jsErrors: loadNet.pageErrors,
      console: loadNet.console.slice(0, 5),
      apiCount: loadNet.api.length,
      slowApi,
      elements: els.length,
      danger: danger.map((d) => `${d.n}${d.d ? ` [disabled${d.why ? `: ${d.why}` : ""}]` : ""}`),
      deep,
    });
    for (const a of loadNet.api) emit("api", { role: u.role, page: pat, ...a });
    if (!deep || r.gotoErr || !r.h1ok) continue;
    state.deep.push(pat);
    saveState(state);

    // Bosiladigan elementlar: faqat birinchi qatordagi (row ≤ 0) va dublikatsiz
    const keysToClick = els.filter((e) => e.row <= 0).map((e) => e.key);
    let clicks = 0;
    for (const key of keysToClick) {
      if (clicks >= MAX_CLICKS_PER_PAGE) {
        emit("note", { role: u.role, page: pat, note: `limit: ${keysToClick.length - clicks} ta element bosilmadi` });
        break;
      }
      let cur: El[] = [];
      try {
        cur = await discover(page);
      } catch {
        /* */
      }
      let el = cur.find((e) => e.key === key);
      if (!el) {
        await openPage(page, href, net);
        cur = await discover(page).catch(() => []);
        el = cur.find((e) => e.key === key);
        if (!el) continue;
      }
      const cls = classify(el);
      if (cls === "danger") {
        emit("click", {
          role: u.role,
          page: pat,
          el: el.name,
          ek: el.kind,
          verdict: "skip",
          note: "qaytarib boʻlmaydigan amal — bosilmadi",
          disabled: el.disabled,
          why: el.disabledWhy,
        });
        continue;
      }
      if (el.disabled) {
        emit("click", { role: u.role, page: pat, el: el.name, ek: el.kind, verdict: "disabled", why: el.disabledWhy });
        continue;
      }
      if (el.kind === "checkbox" && el.row < 0 && /barchasi|hammasi|all/i.test(el.name) === false && !el.name) continue;
      clicks++;
      let res = await clickOne(page, el, cls, net);
      let retried = false;
      if (res.err) {
        // Crawler artefakti boʻlmasin: sahifani qayta ochib, bir marta yana urinib koʻramiz
        await openPage(page, href, net);
        const again = (await discover(page).catch(() => [] as El[])).find((e) => e.key === key);
        if (again) {
          res = await clickOne(page, again, cls, net);
          retried = true;
        }
      }
      emit("click", { role: u.role, page: pat, el: el.name, ek: el.kind, cls, retried, ...res });
      if (res.changed) await openPage(page, href, net);
    }
  }
  if (queue.length) emit("note", { role: u.role, note: `sahifa limiti: ${queue.length} ta sahifa qoldi`, rest: queue.slice(0, 20) });
  for (const p of menu) if (!state.allPages.includes(p)) state.allPages.push(p);
  saveState(state);
  await ctx.close();
}

/** Bosh administrator foydalanuvchisi seed'da yoʻq — CEO yaratadi (faqat CI test bazasida). */
test("audit: Bosh administrator foydalanuvchisini yaratish", async ({ page }) => {
  test.setTimeout(120_000);
  mkdirSync(OUT, { recursive: true });
  writeFileSync(`${OUT}/audit.jsonl`, "");
  saveState({ deep: [], allPages: [] });
  try {
    const u = USERS[0];
    const e = await login(page, u);
    if (e) throw new Error(e);
    await page.goto("/settings/employees");
    await page.getByRole("button", { name: "Xodim qoʻshish" }).first().click();
    const panel = page.getByRole("dialog", { name: "Yangi xodim" });
    await panel.getByLabel(/^Familiya\s*\*?$/).fill("Administratorov");
    await panel.getByLabel(/^Ism\s*\*?$/).fill("Anvar");
    await panel.getByLabel(/^Telefon\s*\*?$/).fill("917770099");
    await panel.getByRole("combobox", { name: "Rol", exact: true }).click();
    await page.getByRole("option", { name: /^Bosh administrator$/ }).click();
    await panel.getByLabel(/^Login\s*\*?$/).fill("admin.1");
    await panel.getByRole("button", { name: "Saqlash", exact: true }).click();
    const creds = page.getByRole("dialog", { name: "Kirish maʼlumotlari" });
    await creds.getByText("admin.1", { exact: true }).waitFor({ timeout: 10_000 });
    const temp = ((await creds.locator(".font-mono").nth(1).textContent()) ?? "").trim();
    await creds.getByRole("button", { name: "Tayyor" }).click();
    await page.context().clearCookies();
    await page.goto("/login");
    await page.getByLabel(/^Login\s*\*?$/).fill("admin.1");
    await page.getByLabel(/^Parol\s*\*?$/).fill(temp);
    await page.getByRole("button", { name: "Kirish", exact: true }).click();
    await page.waitForURL(/\/password/, { timeout: 15_000 });
    await page.getByLabel(/^Yangi parol\s*\*?$/).fill(PASSWORD);
    await page.getByLabel(/^Yangi parolni takrorlang\s*\*?$/).fill(PASSWORD);
    await page.getByRole("button", { name: "Parolni saqlash" }).click();
    await page.getByRole("button", { name: "Davom etish" }).click();
    emit("setup", { ok: true, note: "admin.1 (Bosh administrator) yaratildi" });
  } catch (e) {
    emit("setup", { ok: false, note: String(e).slice(0, 300) });
  }
});

/** Parallel ikkinchi yugurish uchun: AUDIT_REVERSE=1 — rollar teskari tartibda (CEO oxirida). */
const ORDER = process.env.AUDIT_REVERSE ? [...USERS].reverse() : USERS;

for (const u of ORDER) {
  test(`audit: ${u.role} (${u.login})`, async ({ browser }) => {
    try {
      await crawlRole(browser, u, test.info());
    } catch (e) {
      emit("error", { role: u.role, error: String(e).slice(0, 400) });
    }
  });
}

/** Ruxsat tekshiruvi: har rol oʻz menyusida YOʻQ sahifalarni toʻgʻridan-toʻgʻri ochadi — maʼlumot koʻrinmasligi kerak. */
test("audit: menyuda yoʻq sahifalarga toʻgʻridan-toʻgʻri kirish", async ({ browser }) => {
  test.setTimeout(60 * 60_000);
  const state = loadState();
  const lines = readFileSync(`${OUT}/audit.jsonl`, "utf8").split("\n").filter(Boolean);
  const menus = new Map<string, string[]>();
  for (const l of lines) {
    const o = JSON.parse(l.replace(/^AUDIT_JSON /, "")) as { kind: string; role: string; menu?: string[] };
    if (o.kind === "menu" && o.menu) menus.set(o.role, o.menu);
  }
  for (const u of USERS.slice(3)) {
    const menu = menus.get(u.role);
    if (!menu) continue;
    try {
      const ctx = await browser.newContext({ baseURL: BASE, locale: "uz-UZ", timezoneId: "Asia/Tashkent" });
      const page = await ctx.newPage();
      const net = { cur: newNet() };
      await setup(page, net);
      if (await login(page, u)) {
        await ctx.close();
        continue;
      }
      for (const href of state.allPages.filter((p) => !menu.includes(p) && p !== "/")) {
        net.cur = newNet();
        await page.goto(href).catch(() => undefined);
        await page.waitForLoadState("networkidle", { timeout: 6_000 }).catch(() => undefined);
        await page.waitForTimeout(300);
        const finalPath = new URL(page.url()).pathname;
        const denied = await crashText(page);
        const ok200 = net.cur.api.filter((a) => a.status === 200).map((a) => a.path);
        const forb = net.cur.api.filter((a) => a.status === 403).length;
        emit("access", {
          role: u.role,
          page: href,
          finalPath,
          denied: denied.filter((d) => DENIED.includes(d)).length > 0,
          api200: [...new Set(ok200)].slice(0, 8),
          api403: forb,
          jsErrors: net.cur.pageErrors,
        });
      }
      await ctx.close();
    } catch (e) {
      emit("error", { role: u.role, error: `access: ${String(e).slice(0, 300)}` });
    }
  }
});
