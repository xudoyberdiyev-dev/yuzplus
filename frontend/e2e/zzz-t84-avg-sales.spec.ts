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

test("T8-4 / T9: Oʻrtacha sotuv — qidiruv, roʻyxat, bitta dori koʻrinishi, buyurtma roʻyxati", async ({ page }) => {
  await login(page);
  await page.goto("/avg-sales");
  // T9-1: tepada katta qidiruv — faqat dorilar
  await expect(page.getByPlaceholder("dori nomi, xalqaro nomi yoki shtrix-kod")).toBeVisible();
  await expect(page.getByRole("heading", { name: "Oʻrtacha sotuv va buyurtma tavsiyasi" })).toBeVisible();
  // OS3 (egasi 12.12): dastur dizayni — sahifa sarlavhasi (h1), taklif rasmidagi qora sarlavha chiziqlari yoʻq
  await expect(page.getByRole("heading", { level: 1, name: "Oʻrtacha sotuv va buyurtma tavsiyasi" })).toBeVisible();
  await expect(page.getByTestId("avg-sales-page").locator(".bg-brand-900")).toHaveCount(0);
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
    // T9-2: bitta dori — URL ?product=ID, taʼminotchilar, seriyalar, «Nega shuncha?»
    await expect(page).toHaveURL(/\/avg-sales\?product=\d+$/);
    await expect(page.getByTestId("avg-product-view")).toBeVisible();
    await expect(page.getByRole("heading", { name: "Taʼminotchilar — bu dori kimdan kelgan" })).toBeVisible();
    await expect(page.getByRole("heading", { name: "Qoldiq seriyalar boʻyicha" })).toBeVisible();
    await expect(page.getByRole("heading", { name: /^Nega / })).toBeVisible();
    await page.getByRole("button", { name: "Roʻyxatga qoʻshish" }).click();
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
  await page.goto("/avg-sales");
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.getByRole("button", { name: "Filtrlar" })).toBeVisible();
});
