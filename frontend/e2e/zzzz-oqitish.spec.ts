import { test, type Browser, type Page } from "@playwright/test";
import { mkdirSync, writeFileSync } from "node:fs";

/**
 * OQ-1 (egasi 16.12.2026): xodimlarni oʻqitish prezentatsiyalari uchun skrinshotlar.
 * Faqat «Oʻqitish skrinshotlari» workflow’ida (OQITISH_SHOTS=1): CI’dagi test bazasi (namuna maʼlumot, production EMAS),
 * har rol bilan kirib, menyusidagi har sahifani, undagi «yangi» forma va birinchi hujjat kartasini hamda rolga xos
 * qoʻshimcha sahifalarni 1440×900 da suratga oladi. Workflow barcha xodimlarga bitta parol oʻrnatadi (faqat runner bazasi).
 * Natija: `${OUT}/<rol>/NN-<nom>.jpg` + `${OUT}/<rol>/manifest.json` (sahifa yoʻli, menyu nomi, sarlavha).
 */
const OUT = process.env.OQITISH_DIR ?? "/tmp/oqitish";
const PASSWORDS = ["Yangi-CEO-parol-2026", "Rol-parol-2026", "Operator-parol-2026", "Boshlangich-parol-2026"];

type Role = { dir: string; login: string; phone?: boolean; extra?: string[]; act?: string };
const OWNER_EXTRA = ["/opening", "/opening/goods/new", "/settings/employees", "/settings/roles", "/cash/close", "/approvals"];
const ROLES: Role[] = [
  { dir: "01-direktor", login: "director.1", extra: OWNER_EXTRA },
  { dir: "01-bosh-admin", login: process.env.E2E_CEO_LOGIN ?? "ceo", extra: OWNER_EXTRA },
  { dir: "02-filial-rahbari", login: "manager.1", extra: ["/approvals", "/panel-monitor"] },
  { dir: "03-operator", login: "operator.1", extra: ["/orders/new"] },
  { dir: "04-xarid", login: "buyer.1", extra: ["/receipts/new", "/expected-receipts", "/avg-sales"] },
  { dir: "05-buxgalter", login: "accountant.1", extra: ["/payments/yt/new", "/payments/mt/new", "/reconciliations/new"] },
  { dir: "06-kassir", login: "cashier.1", extra: ["/payments/mt/new", "/cash/ops/new", "/cash/close", "/cash/shortages"] },
  {
    dir: "07-ombor-mudiri",
    login: "keeper.1",
    extra: ["/opening", "/opening/goods/new", "/inventory-counts/new", "/write-offs/new", "/warehouse-transfers/new"],
  },
  { dir: "08-yiguvchi", login: "picker.1", phone: true, act: "Yigʻishni boshlash" },
  { dir: "09-markirovkachi", login: "marker.1", phone: true, act: "Markirovkani boshlash" },
  { dir: "10-haydovchi", login: "driver.1", phone: true },
];

type Entry = { file: string; path: string; menu: string; title: string; kind: "sahifa" | "yangi" | "karta" | "telefon" | "amal" };

function slug(path: string) {
  return (
    path
      .replace(/^\//, "")
      .replace(/[?#].*$/, "")
      .replace(/[^a-z0-9]+/gi, "-")
      .replace(/^-|-$/g, "")
      .toLowerCase() || "bosh"
  );
}

async function settle(page: Page) {
  await page.waitForLoadState("networkidle", { timeout: 8_000 }).catch(() => undefined);
  await page.waitForTimeout(700);
}

async function title(page: Page) {
  return (
    (
      await page
        .getByRole("heading", { level: 1 })
        .first()
        .textContent({ timeout: 1_500 })
        .catch(() => "")
    )?.trim() ?? ""
  );
}

async function login(browser: Browser, baseURL: string | undefined, login: string, phone = false) {
  const ctx = await browser.newContext({
    baseURL,
    viewport: phone ? { width: 390, height: 844 } : { width: 1440, height: 900 },
    deviceScaleFactor: phone ? 2 : 1,
    colorScheme: "light",
    locale: "uz-UZ",
    timezoneId: "Asia/Tashkent",
  });
  const host = new URL(baseURL ?? "http://localhost:3000").hostname;
  await ctx.addCookies([{ name: "YUZPLUS_LOCALE", value: "uz-Latn", domain: host, path: "/" }]);
  const page = await ctx.newPage();
  for (const password of PASSWORDS) {
    await page.goto("/login");
    await page.getByLabel("Login", { exact: true }).fill(login);
    await page.getByLabel("Parol", { exact: true }).fill(password);
    await page.getByRole("button", { name: /kirish/i }).click();
    const ok = await page
      .waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10_000 })
      .then(() => true)
      .catch(() => false);
    if (ok) break;
  }
  await settle(page);
  return { ctx, page };
}

test.describe("oʻqitish skrinshotlari", () => {
  test.skip(!process.env.OQITISH_SHOTS, "faqat «Oʻqitish skrinshotlari» workflow’ida");
  test.describe.configure({ mode: "serial" });

  test("login sahifasi", async ({ page }) => {
    mkdirSync(OUT, { recursive: true });
    await page.goto("/login");
    await settle(page);
    await page.screenshot({ path: `${OUT}/00-login.jpg`, type: "jpeg", quality: 72 });
  });

  for (const role of ROLES) {
    test(`${role.dir}: menyu sahifalari`, async ({ browser, baseURL }) => {
      test.setTimeout(900_000);
      const dir = `${OUT}/${role.dir}`;
      mkdirSync(dir, { recursive: true });
      const manifest: Entry[] = [];
      let n = 0;
      const { ctx, page } = await login(browser, baseURL, role.login);
      const save = async (path: string, menu: string, kind: Entry["kind"], p: Page = page) => {
        n += 1;
        const file = `${String(n).padStart(2, "0")}-${slug(path)}${kind === "sahifa" ? "" : `-${kind}`}.jpg`;
        await p.screenshot({ path: `${dir}/${file}`, type: "jpeg", quality: 72 });
        manifest.push({ file, path, menu, title: await title(p), kind });
      };

      // Bosh sahifa
      await save("/", "Bosh sahifa", "sahifa");

      const nav = page.getByRole("navigation", { name: "Asosiy menyu" });
      const links = await nav
        .locator("a[href]")
        .evaluateAll((els) =>
          els.map((e) => ({ href: e.getAttribute("href") ?? "", text: (e.textContent ?? "").replace(/\s+/g, " ").trim() })),
        )
        .catch(() => [] as { href: string; text: string }[]);
      const seen = new Set<string>(["/"]);
      const items = links.filter((l) => l.href.startsWith("/") && !seen.has(l.href) && seen.add(l.href));
      for (const e of role.extra ?? []) if (!seen.has(e)) items.push({ href: e, text: "" });
      items.push({ href: "/profile", text: "Profil" });

      for (const item of items) {
        seen.add(item.href);
        await page.goto(item.href).catch(() => undefined);
        await settle(page);
        if (page.url().includes("/login")) break;
        await save(item.href, item.text, "sahifa");
        const base = item.href.replace(/[?#].*$/, "");
        if (base === "/" || base === "/profile" || !item.text) continue;
        // Shu sahifadagi «yangi» forma havolasi
        const hrefs = await page
          .locator("a[href]")
          .evaluateAll((els) => els.map((e) => e.getAttribute("href") ?? ""))
          .catch(() => [] as string[]);
        const esc = base.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
        const newHref = hrefs.find((h) => new RegExp(`^${esc}(/[a-z-]+)?/new(\\?|$)`).test(h));
        if (newHref && !seen.has(newHref)) {
          seen.add(newHref);
          await page.goto(newHref).catch(() => undefined);
          await settle(page);
          await save(newHref, item.text, "yangi");
        }
        // Birinchi hujjat/karta: havola boʻlsa — ochiladi, boʻlmasa jadvalning birinchi qatori bosiladi
        await page.goto(item.href).catch(() => undefined);
        await settle(page);
        const cardHref = hrefs.find((h) => new RegExp(`^${esc}/\\d+$`).test(h));
        if (cardHref) {
          await page.goto(cardHref).catch(() => undefined);
          await settle(page);
          await save(cardHref, item.text, "karta");
          continue;
        }
        const row = page.locator("main table tbody tr").first();
        if (await row.isVisible().catch(() => false)) {
          const before = page.url();
          const cell = row.locator("td").nth(2);
          await ((await cell.isVisible().catch(() => false)) ? cell : row).click({ timeout: 3_000 }).catch(() => undefined);
          await settle(page);
          const opened =
            page.url() !== before ||
            (await page
              .getByRole("dialog")
              .first()
              .isVisible()
              .catch(() => false));
          if (opened) await save(page.url().replace(/^https?:\/\/[^/]+/, ""), item.text, "karta");
          await page.keyboard.press("Escape").catch(() => undefined);
        }
      }
      // Rolga xos amal (masalan, «Yigʻishni boshlash») — ish oynasini koʻrsatish uchun
      if (role.act) {
        await page.goto("/").catch(() => undefined);
        await settle(page);
        const btn = page.getByRole("button", { name: role.act }).first();
        if (await btn.isVisible().catch(() => false)) {
          await save("/", `${role.act} — oldin`, "amal");
          await btn.click().catch(() => undefined);
          await settle(page);
          await save("/", role.act, "amal");
        }
      }
      await ctx.close();

      // Telefon koʻrinishi (yigʻuvchi, markirovkachi, haydovchi — asosan telefonda ishlaydi)
      if (role.phone) {
        const m = await login(browser, baseURL, role.login, true);
        for (const item of [{ href: "/", text: "Bosh sahifa" }, ...items.slice(0, 6)]) {
          await m.page.goto(item.href).catch(() => undefined);
          await settle(m.page);
          await save(item.href, item.text, "telefon", m.page);
        }
        await m.ctx.close();
      }
      writeFileSync(`${dir}/manifest.json`, JSON.stringify({ login: role.login, items: manifest }, null, 2));
    });
  }
});
