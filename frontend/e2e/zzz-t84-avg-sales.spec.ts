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

test("T8-4 / T9 / V1Y-8: Oʻrtacha sotuv — kartalar, buyurtma jadvali, yon panel, Excel", async ({ page }) => {
  await login(page);
  await page.goto("/avg-sales");
  // V1Y-8 (egasi 15.12): A varianti — sarlavha, Davr/Zaxira, katta qidiruv, «Buyurtma berish kerak»
  await expect(page.getByRole("heading", { level: 1, name: "Oʻrtacha sotuv va buyurtma" })).toBeVisible();
  await expect(page.getByPlaceholder("dori nomi, xalqaro nomi yoki shtrix-kod")).toBeVisible();
  await expect(page.getByText("Davr", { exact: true })).toBeVisible();
  await expect(page.getByText("Zaxira", { exact: true })).toBeVisible();
  await expect(page.getByTestId("avg-sales-page").locator(".bg-brand-900")).toHaveCount(0);

  // CEO (barcha filiallar, oʻz filiali yoʻq) — sahifada «Filial» tanlovi, standart birinchi filial (egasi 16.12)
  await expect(page.getByTestId("avg-sales-page").getByText("Filial", { exact: true }).first()).toBeVisible();
  const table = page.getByTestId("avg-order-table");
  await expect(table).toBeVisible();
  const first = table.locator("tbody tr").first().getByRole("button");
  await expect(
    first
      .or(page.getByText("Dori topilmadi"))
      .or(page.getByText("Hozir buyurtma berish kerak boʻlgan dori yoʻq"))
      .or(page.getByText("Filialni tanlang", { exact: true }))
      .first(),
  ).toBeVisible();
  if ((await page.getByText("Filialni tanlang", { exact: true }).count()) > 0) return;
  if ((await page.getByText("Dori topilmadi").count()) > 0) return;

  const cards = page.getByTestId("avg-cards");
  await expect(cards.getByRole("button", { name: /Shoshilinch/ })).toBeVisible();
  await expect(cards.getByRole("button", { name: /Yaqinda tugaydi/ })).toBeVisible();
  await expect(cards.getByRole("button", { name: /Yetarli/ })).toBeVisible();
  const orderCard = cards.getByRole("button", { name: /Buyurtma roʻyxati/ });
  await expect(orderCard).toBeVisible();

  // Karta bosilsa — shu guruh filtrlanadi, yana bosilsa — olib tashlanadi
  await cards.getByRole("button", { name: /Yetarli/ }).click();
  await expect(cards.getByRole("button", { name: /Yetarli/ })).toHaveAttribute("aria-pressed", "true");
  await expect(table.getByRole("heading", { name: "Yetarli", exact: true })).toBeVisible();
  await cards.getByRole("button", { name: /Yetarli/ }).click();
  await expect(table.getByRole("heading", { name: "Buyurtma berish kerak", exact: true })).toBeVisible();

  if ((await first.count()) > 0) {
    // Belgini olib tashlash — «Buyurtma roʻyxati» kartasi kamayadi
    const box = table.locator("tbody tr").first().getByRole("checkbox");
    if (await box.isEnabled()) {
      const before = (await orderCard.innerText()).trim();
      await box.uncheck({ force: true });
      await expect(orderCard).not.toHaveText(before);
      await box.check({ force: true });
      await expect(orderCard).toHaveText(before);
      await expect(table.getByRole("button", { name: "Excel — taʼminotchilarga" })).toBeEnabled();
    }
    // Dori nomi — batafsil yon panelda (URL ?product=ID), roʻyxat orqada qoladi
    await first.click();
    await expect(page).toHaveURL(/\/avg-sales\?product=\d+$/);
    const panel = page.getByRole("dialog");
    await expect(panel.getByTestId("avg-product-view")).toBeVisible();
    await expect(panel.getByRole("heading", { name: "Taʼminotchilar — bu dori kimdan kelgan" })).toBeVisible();
    await expect(panel.getByRole("heading", { name: "Qoldiq seriyalar boʻyicha" })).toBeVisible();
    await expect(panel.getByRole("heading", { name: /^Nega / })).toBeVisible();
    await panel.getByRole("button", { name: "Yopish" }).click();
    await expect(page).toHaveURL(/\/avg-sales$/);
    await expect(table).toBeVisible();
  }

  // Telefon koʻrinishi: kartalar 2×2, jadval → kartochkalar
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(cards.getByRole("button", { name: /Shoshilinch/ })).toBeVisible();
  await expect(table.locator("table")).toHaveCount(0);
});
