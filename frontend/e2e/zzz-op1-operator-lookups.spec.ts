import { expect, test, type Page } from "@playwright/test";

/**
 * OP1 (egasi 01.12.2026): Operator menyusida «Boshqa maʼlumotnomalar» (/dictionaries) yoʻq, lekin buyurtma/mijoz
 * kartalaridagi tanlash roʻyxatlari (hudud, ishlab chiqaruvchi…) ishlaydi. Direktorda boʻlim qoladi.
 */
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

async function navHrefs(page: Page) {
  const nav = page.getByRole("navigation", { name: "Asosiy menyu" });
  await expect(nav.getByRole("link").first()).toBeVisible();
  return nav.locator("a[href]").evaluateAll((els) => els.map((e) => e.getAttribute("href") ?? ""));
}

test("OP1: Operator — «Boshqa maʼlumotnomalar» yoʻq, tanlash roʻyxatlari ishlaydi", async ({ page }) => {
  await login(page, OPERATOR);
  expect(await navHrefs(page)).not.toContain("/dictionaries");
  expect((await page.request.get("/api/dictionaries-overview")).status()).toBe(403);
  for (const kind of ["REGION", "MANUFACTURER"]) {
    expect((await page.request.get(`/api/dictionaries/${kind}`)).status(), kind).toBe(200);
  }
  expect((await page.request.get("/api/price-types")).status()).toBe(200);
});

test("OP1: Direktor — «Boshqa maʼlumotnomalar» joyida", async ({ page }) => {
  await login(page, CEO);
  expect(await navHrefs(page)).toContain("/dictionaries");
});
