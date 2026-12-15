import { expect, test, type Page } from "@playwright/test";

/**
 * DH (egasi 04.12.2026): Direktor analitikasi bosh sahifasi va R1–R5 hisobotlari ochiladi (Direktor — ceo); Operator — ruxsat yoʻq.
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

test("DH: Direktor — analitika bosh sahifasi, R1–R5 kartalari va hisobotlar ochiladi", async ({ page }) => {
  const errors: string[] = [];
  page.on("pageerror", (e) => errors.push(e.message));
  await login(page, CEO);
  await page.getByRole("link", { name: "Direktor analitikasi" }).first().click();
  await expect(page).toHaveURL(/\/reports\/director$/);
  await expect(page.getByRole("heading", { level: 1, name: "Direktor analitikasi" })).toBeVisible();
  await expect(page.getByRole("heading", { name: "Bu oy nima boʻlyapti" })).toBeVisible();
  await expect(page.getByRole("heading", { name: "Bugun eʼtibor bering" })).toBeVisible();
  await expect(page.getByText("Savdo (QQS bilan)")).toBeVisible();
  await expect(page.getByRole("region", { name: "Asosiy koʻrsatkichlar" }).getByText("Tushgan pul")).toBeVisible();

  const reports: [string, RegExp][] = [
    ["Foyda va zarar", /profit-loss/],
    ["Pul oqimi prognozi", /cash-flow/],
    ["Reja va fakt", /plan-fact/],
    ["Qarz va undirish", /debt-collection/],
    ["Ombor salomatligi", /stock-health/],
  ];
  for (const [title, url] of reports) {
    await page.goto("/reports/director");
    const tile = page.getByRole("link").filter({ has: page.getByRole("heading", { level: 3, name: title }) });
    await expect(tile).toBeVisible();
    await tile.click();
    await expect(page).toHaveURL(url);
    await expect(page.getByRole("heading", { level: 1, name: title })).toBeVisible();
    // Yoʻl: «Direktor analitikasi» → bosh sahifa
    await expect(page.getByRole("navigation", { name: "Yoʻl" }).getByRole("link", { name: "Direktor analitikasi" })).toHaveAttribute(
      "href",
      "/reports/director",
    );
  }
  expect(errors).toEqual([]);
});

test("DH: Operator — direktor analitikasiga ruxsat yoʻq", async ({ page }) => {
  await login(page, OPERATOR);
  await expect(page.getByRole("link", { name: "Direktor analitikasi" })).toHaveCount(0);
  await page.goto("/reports/director");
  await expect(page.getByText("Direktor analitikasini koʻrish uchun hisobotlar ruxsati kerak.", { exact: false })).toBeVisible();
  expect((await page.request.get("/api/reports/director/summary")).status()).toBe(403);
});
