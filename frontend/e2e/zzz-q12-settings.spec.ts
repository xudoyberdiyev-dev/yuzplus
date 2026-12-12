import { expect, test, type Page } from "@playwright/test";

/**
 * Q12-5 (egasi 12.12.2026): Sozlamalar — kompaniya rekvizitlari (Chop etish), PIN ikki sozlamasi bitta «PIN himoyasi» qatorida,
 * «Hozirgi taʼsir» (oxirgi 30 kun), Telegram kunlik hisobot qabul qiluvchilari. Server mantigʻi — SettingsIT, TelegramDailyReportIT.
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

test("Direktor: rekvizitlar, PIN himoyasi, hozirgi taʼsir va kunlik hisobot", async ({ page }) => {
  await login(page, "director.1");
  await page.goto("/settings");
  await expect(page.getByRole("heading", { name: "Sozlamalar", level: 1 })).toBeVisible();

  await page.getByRole("button", { name: "Pul va tasdiqlar", exact: true }).click();
  await expect(page.getByText(/^Hozirgi taʼsir: oxirgi 30 kunda .* kassa chiqimi/)).toBeVisible();

  await page.getByRole("button", { name: "Chop etish", exact: true }).click();
  await expect(page.getByText("Kompaniya rekvizitlari", { exact: true })).toBeVisible();
  await expect(page.getByText(/^Toshkent/).first()).toBeVisible();

  await page.getByRole("button", { name: "Telegram", exact: true }).click();
  await expect(page.getByText("Kunlik hisobot", { exact: true })).toBeVisible();

  await page.getByRole("button", { name: "Xavfsizlik", exact: true }).click();
  await expect(page.getByText("PIN himoyasi", { exact: true })).toBeVisible();
  await expect(page.getByLabel("Notoʻgʻri urinishlar")).toBeVisible();
  await expect(page.getByLabel("Bloklash vaqti")).toBeVisible();
  await expect(page.getByText("PIN — notoʻgʻri urinishlar")).toHaveCount(0);
});
