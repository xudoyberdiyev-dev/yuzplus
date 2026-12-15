import { expect, test, type Locator, type Page } from "@playwright/test";

/**
 * V1Y-5 K6: hisobotlar «Sevimlilar» (yulduzcha, serverda foydalanuvchi boʻyicha) va saqlangan filtrlar.
 * Yulduzcha → katalog tepasida «Sevimlilar» guruhi (qayta yuklanganda ham) → olib tashlansa guruh yoʻqoladi.
 * Savdo hisobotida filtrlarni nom bilan saqlash → «Filtrlar» menyusidan qoʻllash → oʻchirish.
 */
test.describe.configure({ mode: "serial" });

const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const FILTER = "K6 haftalik mijozlar";

function field(page: Page | Locator, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page) {
  await page.context().clearCookies();
  await page.goto("/login");
  await field(page, "Login").fill(CEO_LOGIN);
  await field(page, "Parol").fill(CEO_PASSWORD);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

test("V1Y-5 K6: sevimli hisobot katalog tepasida", async ({ page }) => {
  await login(page);
  await page.goto("/reports");
  const favs = page.getByRole("region", { name: "Sevimlilar" });
  await expect(page.getByRole("heading", { name: "Hisobotlar", level: 1 })).toBeVisible();
  await expect(favs).toHaveCount(0);

  await page.getByRole("button", { name: "«Qaytarishlar» ni sevimlilarga qoʻshish" }).click();
  await expect(favs).toBeVisible();
  await expect(favs.getByRole("link", { name: /^Qaytarishlar/ })).toBeVisible();

  // Serverda saqlanadi — qayta yuklanganda ham tepada
  await page.reload();
  await expect(favs.getByRole("link", { name: /^Qaytarishlar/ })).toBeVisible();

  await favs.getByRole("button", { name: "«Qaytarishlar» ni sevimlilardan olib tashlash" }).click();
  await expect(favs).toHaveCount(0);
});

test("V1Y-5 K6: saqlangan filtr — saqlash, qoʻllash, oʻchirish", async ({ page }) => {
  await login(page);
  await page.goto("/reports/sales?groupBy=CUSTOMER");
  await expect(page.getByRole("heading", { name: "Savdo", level: 1 })).toBeVisible();
  await page.getByRole("radio", { name: "Shu hafta" }).click();
  await page.getByRole("button", { name: "Saqlash", exact: true }).click();
  const dlg = page.getByRole("dialog", { name: "Hisobotni saqlash" });
  await field(dlg, "Nomi").fill(FILTER);
  await dlg.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(dlg).toHaveCount(0);

  // Boshqa filtr bilan ochib, saqlanganini qoʻllash
  await page.goto("/reports/sales?groupBy=PAYMENT_TYPE&period=month");
  await page.getByRole("button", { name: /^Filtrlar/ }).click();
  const menu = page.getByRole("menu", { name: "Saqlangan filtrlar" });
  await menu.getByRole("menuitem", { name: FILTER }).click();
  await expect(page).toHaveURL(/period=week/);
  await expect(page).toHaveURL(/groupBy=CUSTOMER/);
  await expect(page.getByRole("radio", { name: "Shu hafta" })).toBeChecked();

  // Katalogdagi «Mening hisobotlarim» ham serverdan
  await page.goto("/reports");
  await expect(page.getByRole("region", { name: "Mening hisobotlarim" }).getByRole("link", { name: FILTER })).toBeVisible();

  // Oʻchirish
  await page.goto("/reports/sales");
  await page.getByRole("button", { name: /^Filtrlar/ }).click();
  await menu.getByRole("button", { name: `«${FILTER}» ni oʻchirish` }).click();
  await expect(menu.getByRole("menuitem", { name: FILTER })).toHaveCount(0);
});
