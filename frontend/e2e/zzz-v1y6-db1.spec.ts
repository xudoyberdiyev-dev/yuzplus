import { expect, test, type Page } from "@playwright/test";

/**
 * V1Y-6 DB1: direktor bosh sahifasi — oy boshidan KPI (savdo + reja chizigʻi + oy oxiri prognozi, yalpi foyda + marja, tushgan pul +
 * inkassatsiya) va «Kassada hozir» kartasida pul necha kunga yetishi. Qiymatlar brauzerda toʻldiriladi (haqiqiy javob + page.route) —
 * e2e bazasida reja / chiqim boʻlmasligi mumkin; server hisobi — DirectorHomeDb1IT.
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page, login: string) {
  await page.context().clearCookies();
  await page.goto("/login");
  await field(page, "Login").fill(login);
  await field(page, "Parol").fill(PASSWORD);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

type Kpi = Record<string, string | number | null>;

async function patch(page: Page, kpi: Kpi) {
  await page.route("**/api/home/director**", async (route) => {
    const res = await route.fetch();
    const body = await res.json();
    body.monthKpi = { ...body.monthKpi, ...kpi };
    await route.fulfill({ response: res, json: body });
  });
}

test("DB1: savdo rejasi, prognoz, yalpi foyda, inkassatsiya va pul yetmasligi ogohlantirishi", async ({ page }) => {
  await patch(page, {
    sales: "1500000.00",
    plan: "3000000.00",
    planPct: 50,
    forecast: "3100000.00",
    forecastPct: 103,
    gross: "420000.00",
    marginPct: "28.0",
    collected: "1200000.00",
    collectionPct: 80,
    avgDailyOut: "500000.00",
    cashDays: 5,
    cashWarnDays: 7,
  });
  await login(page, "director.1");
  const month = page.getByTestId("db1-month");
  await expect(month.getByRole("heading", { name: /Oy boshidan/ })).toBeVisible();
  const sales = page.getByTestId("db1-sales");
  await expect(sales).toContainText("1 500 000,00");
  await expect(sales).toContainText("rejaning 50 %");
  await expect(sales).toContainText("3 100 000,00");
  await expect(sales).toContainText("reja bajariladi (103 %)");
  const gross = page.getByTestId("db1-gross");
  await expect(gross).toContainText("420 000,00");
  await expect(gross).toContainText("28,0 %");
  const collected = page.getByTestId("db1-collected");
  await expect(collected).toContainText("1 200 000,00");
  await expect(collected).toContainText("80 %");
  const runway = page.getByTestId("db1-runway");
  await expect(runway).toContainText("5 kundan soʻng yetmasligi mumkin");
  await expect(runway).toHaveClass(/text-warning/);
  await sales.click();
  await expect(page).toHaveURL(/\/reports\/director\/plan-fact/);
});

test("DB1: reja yoʻq — faqat prognoz; tannarx ruxsati yoʻq — yalpi foyda kartasi chiqmaydi; chiqim yoʻq — necha kun koʻrsatilmaydi", async ({
  page,
}) => {
  await patch(page, {
    plan: null,
    planPct: null,
    forecastPct: null,
    gross: null,
    marginPct: null,
    avgDailyOut: null,
    cashDays: null,
  });
  await login(page, "director.1");
  await expect(page.getByTestId("db1-sales")).toContainText("Reja kiritilmagan — faqat prognoz");
  await expect(page.getByTestId("db1-sales")).toContainText("Oy oxiri prognozi");
  await expect(page.getByTestId("db1-gross")).toHaveCount(0);
  await expect(page.getByTestId("db1-collected")).toBeVisible();
  await expect(page.getByTestId("db1-runway")).toHaveCount(0);
});
