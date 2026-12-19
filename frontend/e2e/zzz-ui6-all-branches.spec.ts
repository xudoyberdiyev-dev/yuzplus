import { expect, test, type Locator, type Page } from "@playwright/test";

/**
 * UI-1 / UI-2 / UI-6 (egasi 16.12, «boshla» 19.12.2026):
 *  - «Barcha filiallar» rejimida Direktor menyudagi har bir sahifani ochadi: API 400/500 yoʻq, «Maʼlumot yuklanmadi» yoʻq;
 *  - «Yangi imkoniyatlar» kaliti yoqilganda — soddalashtirilgan menyu, boʻlim yorliqlari, «Ishga tushirish» roʻyxati;
 *  - kalit oʻchiq — eski menyu (Kassa, Bank alohida).
 */
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";

function field(page: Page | Locator, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page) {
  await page.goto("/login");
  await field(page, "Login").fill(CEO_LOGIN);
  await field(page, "Parol").fill(CEO_PASSWORD);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

/** Kalitni faqat shu brauzerda yoqadi (server javobini oʻzgartirib). */
async function enableNewFeatures(page: Page) {
  await page.route(
    (url) => url.pathname === "/api/shell" || url.pathname === "/api/auth/me",
    async (route) => {
      const res = await route.fetch();
      if (!res.ok()) return route.fulfill({ response: res });
      const body = await res.json();
      const me = route.request().url().includes("/api/shell") ? body.me : body;
      if (me) me.features = Array.from(new Set([...(me.features ?? []), "new_features"]));
      await route.fulfill({ response: res, json: body });
    },
  );
}

/** Menyudagi barcha sahifalar (panel sahifalaridan tashqari) — eski va yangi menyu. */
const ALL_PAGES = [
  "/",
  "/messages",
  "/panel-monitor",
  "/orders",
  "/approvals",
  "/shipments",
  "/box-labels",
  "/receipts",
  "/expected-receipts",
  "/avg-sales",
  "/stock",
  "/expiry",
  "/transfers",
  "/warehouse-transfers",
  "/zone-transfers",
  "/branch-sales",
  "/inventory-counts",
  "/customer-returns",
  "/write-offs",
  "/supplier-returns",
  "/reserve-codes",
  "/opening",
  "/payments",
  "/cash",
  "/bank",
  "/invoices",
  "/debts/customers",
  "/debts/suppliers",
  "/bonuses",
  "/reconciliations",
  "/products",
  "/customers",
  "/suppliers",
  "/prices",
  "/reference-prices",
  "/sales-zones",
  "/dictionaries",
  "/reports/director",
  "/reports",
  "/kpi",
  "/company",
  "/settings/branches",
  "/settings/warehouses",
  "/settings/employees",
  "/settings/roles",
  "/settings/audit",
  "/settings",
  "/settings/launch",
];

test("UI-6: «Barcha filiallar» rejimida hamma sahifa ochiladi (400/500 va yuklanmadi xatosi yoʻq)", async ({ page }) => {
  test.setTimeout(240_000);
  await login(page);
  await page.evaluate(() => localStorage.setItem("yuzplus-branch", JSON.stringify({ state: { branchId: null }, version: 0 })));
  const failures: string[] = [];
  let current = "";
  page.on("response", (r) => {
    const u = new URL(r.url());
    if (u.pathname.startsWith("/api/") && (r.status() === 400 || r.status() >= 500))
      failures.push(`${current}: ${r.status()} ${u.pathname}${u.search}`);
  });
  for (const href of ALL_PAGES) {
    current = href;
    await page.goto(href);
    await page.waitForTimeout(1500);
    if (await page.getByText("Maʼlumot yuklanmadi").count()) failures.push(`${href}: «Maʼlumot yuklanmadi»`);
  }
  expect(failures, failures.join("\n")).toEqual([]);
});

test("UI-1/UI-2: kalit yoqilganda — soddalashtirilgan menyu, boʻlim yorliqlari, ishga tushirish roʻyxati", async ({ page }) => {
  await enableNewFeatures(page);
  await login(page);
  const nav = page.getByRole("navigation", { name: "Asosiy menyu" }).first();
  // Eski URL — oʻsha sahifa, «Kassa va bank» bandi faol (Pul guruhi ochiq), tepada yorliqlar
  await page.goto("/bank");
  await expect(nav.getByRole("link", { name: "Kassa va bank" })).toHaveAttribute("aria-current", "page");
  await expect(nav.getByRole("link", { name: "Qarzlar" })).toBeVisible();
  await expect(nav.getByRole("link", { name: "Bank", exact: true })).toHaveCount(0);
  await expect(nav.getByRole("link", { name: "Boshlangʻich qoldiq" })).toHaveCount(0);
  const tabs = page.getByRole("navigation", { name: "Kassa va bank boʻlimlari" });
  await expect(tabs.getByRole("link", { name: "Bank" })).toHaveAttribute("aria-current", "page");
  await tabs.getByRole("link", { name: "Kassa" }).click();
  await expect(page).toHaveURL(/\/cash$/);

  // Sozlamalar → Ishga tushirish: 8 qadam
  await page.goto("/settings/launch");
  await expect(page.getByRole("heading", { name: "Ishga tushirish", level: 1 })).toBeVisible();
  await expect(page.getByRole("progressbar", { name: "Ishga tushirish" })).toBeVisible();
  // Hammasi bajarilgan boʻlsa roʻyxat yigʻilgan — ochamiz
  const show = page.getByRole("button", { name: "Qadamlarni koʻrsatish" });
  if (await show.isVisible()) await show.click();
  await expect(page.locator("[data-step]")).toHaveCount(8);
  await expect(page.locator('[data-step="RESERVE_CODES"]')).toContainText("Ixtiyoriy");
  await expect(
    page.getByRole("navigation", { name: "Sozlamalar boʻlimlari" }).getByRole("link", { name: "Ishga tushirish" }),
  ).toHaveAttribute("aria-current", "page");
});

test("UI-1: kalit oʻchiq — eski menyu toʻliq ishlaydi", async ({ page }) => {
  await login(page);
  const nav = page.getByRole("navigation", { name: "Asosiy menyu" }).first();
  await page.goto("/bank");
  await expect(nav.getByRole("link", { name: "Bank", exact: true })).toBeVisible();
  await expect(nav.getByRole("link", { name: "Kassa va bank" })).toHaveCount(0);
  await expect(page.getByRole("navigation", { name: "Kassa va bank boʻlimlari" })).toHaveCount(0);
});
