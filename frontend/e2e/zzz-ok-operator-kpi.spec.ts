import { expect, test, type Page } from "@playwright/test";

/**
 * OK (egasi 01.12.2026): operator savdo zonalari, reja va KPI — ikki rol: Direktor (ceo) va Operator (operator.1).
 * roles-chain da «Markaz E2E» zonasi operator.1 ga biriktirilgan, «Baraka Dorixona E2E» — shu zonada.
 */
test.describe.configure({ mode: "serial" });

const CEO = { login: process.env.E2E_CEO_LOGIN ?? "ceo", password: "Yangi-CEO-parol-2026" };
const OPERATOR = { login: "operator.1", password: "Operator-parol-2026" };

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page, user: { login: string; password: string }) {
  await page.goto("/login");
  await field(page, "Login").fill(user.login);
  await field(page, "Parol").fill(user.password);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

async function csrf(page: Page) {
  await page.request.get("/api/auth/csrf");
  return decodeURIComponent((await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
}

type Page50 = { items: { id: number; name: string }[]; total: number };

test("OK: Direktor — reja kiritadi, «Operatorlar KPI» va zona operatori koʻrinadi", async ({ page }) => {
  await login(page, CEO);
  const emps = (await (await page.request.get("/api/employees")).json()) as { id: number; login: string }[];
  const op = emps.find((e) => e.login === OPERATOR.login)!;
  const today = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(new Date());
  const [y, m] = today.split("-").map(Number);
  const last = new Date(Date.UTC(y!, m!, 0)).getUTCDate();
  const mm = String(m).padStart(2, "0");
  const res = await page.request.post("/api/sales-plans", {
    headers: { "X-XSRF-TOKEN": await csrf(page) },
    data: {
      operatorId: op.id,
      periodKind: "MONTH",
      dateFrom: `${y}-${mm}-01`,
      dateTo: `${y}-${mm}-${last}`,
      planAmount: "100000000",
      kpiPct: "7.5",
      overPct: "10",
    },
  });
  expect([201, 409]).toContain(res.status());

  await page.goto("/kpi");
  await expect(page.getByRole("heading", { level: 1, name: "Operatorlar KPI" })).toBeVisible();
  await expect(
    page
      .getByRole("row")
      .filter({ hasText: /Operator/ })
      .first(),
  ).toBeVisible();
  await page.getByRole("tab", { name: "Savdo rejalari" }).click();
  await expect(page.getByRole("cell", { name: "100\u00a0000\u00a0000,00" }).first()).toBeVisible();

  await page.goto("/sales-zones");
  const zoneRow = page.getByRole("row").filter({ hasText: "Markaz E2E" });
  await expect(zoneRow).toBeVisible();
  await expect(zoneRow).not.toContainText("Operator yoʻq");
});

test("OK: Operator — faqat oʻz zonasi mijozlari, bosh sahifada reja va KPI", async ({ page }) => {
  await login(page, CEO);
  const zones = (await (await page.request.get("/api/sales-zones")).json()) as { id: number; name: string }[];
  const zone = zones.find((z) => z.name === "Markaz E2E")!;
  const zoneCustomers = (await (await page.request.get(`/api/sales-zones/${zone.id}/customers`)).json()) as { id: number }[];
  const all = (await (await page.request.get("/api/counterparties?role=CUSTOMER&size=200&status=ALL")).json()) as Page50;
  const outside = all.items.find((c) => !zoneCustomers.some((z) => z.id === c.id));

  await page.context().clearCookies();
  await login(page, OPERATOR);
  const mine = (await (await page.request.get("/api/counterparties?role=CUSTOMER&size=200&status=ALL")).json()) as Page50;
  expect(mine.items.length).toBeGreaterThan(0);
  for (const c of mine.items)
    expect(
      zoneCustomers.some((z) => z.id === c.id),
      c.name,
    ).toBe(true);
  if (outside) expect((await page.request.get(`/api/counterparties/${outside.id}`)).status()).toBe(404);
  // Direktor sahifalari yopiq
  expect((await page.request.get("/api/kpi/operators")).status()).toBe(403);

  await page.goto("/");
  await expect(page.getByRole("heading", { name: "Mening savdo rejam" })).toBeVisible();
  await expect(page.getByRole("progressbar", { name: "Reja bajarilishi" })).toBeVisible();
  await expect(page.getByRole("heading", { name: "Puli tushmagan mijozlar" })).toBeVisible();
});
