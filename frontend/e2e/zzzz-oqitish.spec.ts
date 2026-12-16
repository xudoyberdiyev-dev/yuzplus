import { test, type Browser, type Page } from "@playwright/test";
import { mkdirSync, writeFileSync } from "node:fs";

/**
 * OQ-1 (egasi 16.12.2026): xodimlarni oʻqitish prezentatsiyalari uchun skrinshotlar.
 * Faqat «Oʻqitish skrinshotlari» workflow’ida (OQITISH_SHOTS=1): CI’dagi test bazasi (namuna maʼlumot, production EMAS),
 * har rol bilan kirib, menyusidagi har sahifani va undagi birinchi «yangi» forma / hujjat kartasini 1440×900 da suratga oladi.
 * Natija: `${OUT}/<rol>/NN-<nom>.jpg` + `${OUT}/<rol>/manifest.json` (sahifa yoʻli, menyu nomi, sarlavha).
 */
const OUT = process.env.OQITISH_DIR ?? "/tmp/oqitish";
const PASSWORD = "Rol-parol-2026";
const ROLES: { dir: string; login: string; password: string; phone?: boolean }[] = [
  { dir: "01-direktor", login: "director.1", password: PASSWORD },
  { dir: "01-bosh-admin", login: process.env.E2E_CEO_LOGIN ?? "ceo", password: "Yangi-CEO-parol-2026" },
  { dir: "02-filial-rahbari", login: "manager.1", password: PASSWORD },
  { dir: "03-operator", login: "operator.1", password: "Operator-parol-2026" },
  { dir: "04-xarid", login: "buyer.1", password: PASSWORD },
  { dir: "05-buxgalter", login: "accountant.1", password: PASSWORD },
  { dir: "06-kassir", login: "cashier.1", password: PASSWORD },
  { dir: "07-ombor-mudiri", login: "keeper.1", password: PASSWORD },
  { dir: "08-yiguvchi", login: "picker.1", password: PASSWORD, phone: true },
  { dir: "09-markirovkachi", login: "marker.1", password: PASSWORD, phone: true },
  { dir: "10-haydovchi", login: "driver.1", password: PASSWORD, phone: true },
];

type Entry = { file: string; path: string; menu: string; title: string; kind: "sahifa" | "yangi" | "karta" | "telefon" };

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

async function login(browser: Browser, baseURL: string | undefined, login: string, password: string, phone = false) {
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
  await page.goto("/login");
  await page.getByLabel("Login", { exact: true }).fill(login);
  await page.getByLabel("Parol", { exact: true }).fill(password);
  await page.getByRole("button", { name: /kirish/i }).click();
  await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 20_000 }).catch(() => undefined);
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
      const { ctx, page } = await login(browser, baseURL, role.login, role.password);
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
      items.push({ href: "/profile", text: "Profil" });

      for (const item of items) {
        await page.goto(item.href).catch(() => undefined);
        await settle(page);
        await save(item.href, item.text, "sahifa");
        const base = item.href.replace(/[?#].*$/, "");
        if (base === "/" || base === "/profile") continue;
        // Shu sahifadagi «yangi» forma va birinchi hujjat/karta
        const hrefs = await page
          .locator("main a[href]")
          .evaluateAll((els) => els.map((e) => e.getAttribute("href") ?? ""))
          .catch(() => [] as string[]);
        const newHref = hrefs.find((h) => h === `${base}/new` || h.startsWith(`${base}/new?`));
        const cardHref = hrefs.find((h) => new RegExp(`^${base.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}/\\d+$`).test(h));
        for (const [h, kind] of [
          [newHref, "yangi"],
          [cardHref, "karta"],
        ] as const) {
          if (!h || seen.has(h)) continue;
          seen.add(h);
          await page.goto(h).catch(() => undefined);
          await settle(page);
          await save(h, item.text, kind);
        }
      }
      await ctx.close();

      // Telefon koʻrinishi (yigʻuvchi, markirovkachi, haydovchi — asosan telefonda ishlaydi)
      if (role.phone) {
        const m = await login(browser, baseURL, role.login, role.password, true);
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
