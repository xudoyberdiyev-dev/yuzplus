import { expect, test, type Page } from "@playwright/test";

/**
 * T8-4 (egasi 08.12.2026): «Oʻrtacha sotuv» — sahifa ochiladi (1440 va 390 px), dori bosilsa «Nega shuncha?» oynasi,
 * «Roʻyxatga qoʻshish» → sahifadagi «Buyurtma roʻyxati». Maʼlumot oldingi e2e oqimlaridan (first-run, sotuvlar).
 */
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";

async function login(page: Page) {
  await page.goto("/login");
  await page.getByLabel(/^Login\s*\*?$/).fill(CEO_LOGIN);
  await page.getByLabel(/^Parol\s*\*?$/).fill(CEO_PASSWORD);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

test("T8-4: Oʻrtacha sotuv — roʻyxat, batafsil oyna, buyurtma roʻyxati", async ({ page }) => {
  await login(page);
  await page.goto("/avg-sales");
  await expect(page.getByRole("heading", { name: "Oʻrtacha sotuv va buyurtma tavsiyasi" })).toBeVisible();
  await expect(page.getByText(/^Qizil — 7 kundan kam qoldi/)).toBeVisible();
  await expect(page.getByRole("heading", { name: /^Buyurtma roʻyxati/ })).toBeVisible();

  // Roʻyxat yuklanishini kutamiz (skelet → jadval yoki boʻsh holat), aks holda count() darhol 0 qaytaradi
  const first = page.locator("tbody tr").first().getByRole("button");
  // CEO (barcha filiallar, oʻz filiali yoʻq) — avval filial tanlanadi
  await expect(
    first
      .or(page.getByText("Dori topilmadi"))
      .or(page.getByText("Filialni tanlang", { exact: true }))
      .first(),
  ).toBeVisible();
  if ((await first.count()) > 0) {
    const name = (await page.locator("tbody tr").first().locator(".font-semibold").first().innerText()).trim();
    await first.click();
    await expect(page.getByRole("heading", { name: /^Nega / })).toBeVisible();
    await page.getByRole("button", { name: "Roʻyxatga qoʻshish" }).click();
    await page.keyboard.press("Escape");
    await expect(page.getByRole("listitem").filter({ hasText: name }).first()).toBeVisible();
    await expect(page.getByRole("button", { name: "Excel — taʼminotchiga" }).first()).toBeEnabled();
  } else {
    await expect(
      page
        .getByText("Dori topilmadi")
        .or(page.getByText("Filialni tanlang", { exact: true }))
        .first(),
    ).toBeVisible();
  }

  // Telefon koʻrinishi
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.getByRole("button", { name: "Filtrlar" })).toBeVisible();
});
