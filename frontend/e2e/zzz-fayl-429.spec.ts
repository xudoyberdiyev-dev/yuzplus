import { expect, test } from "@playwright/test";
import { loginAs } from "./login";

/** Ogʻir soʻrovlar chegarasi (429): fayl eksportida xom JSON emas — toast va necha soniyadan keyin urinish; keyin fayl nomi bilan yuklanadi. */
const PASSWORD = "Rol-parol-2026";

test("429: Excel eksport — tushunarli xabar, sahifa joyida; keyingi urinishda fayl server nomi bilan yuklanadi", async ({ page }) => {
  await loginAs(page, "director.1", PASSWORD);
  let limited = true;
  await page.route("**/api/reports/sales/export**", (route) =>
    limited
      ? route.fulfill({
          status: 429,
          headers: { "Retry-After": "17" },
          contentType: "application/problem+json",
          body: JSON.stringify({ status: 429, code: "error.tooManyRequests", detail: "Soʻrovlar juda koʻp." }),
        })
      : route.fulfill({
          status: 200,
          contentType: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
          headers: { "Content-Disposition": 'attachment; filename="savdo-hisoboti.xlsx"' },
          body: "PK",
        }),
  );
  await page.goto("/reports/sales");
  const button = page.getByRole("button", { name: "Excelʼga yuklab olish" });
  await button.click();
  const alert = page.getByRole("alert").filter({ hasText: "17 soniyadan keyin qayta urining" });
  await expect(alert).toBeVisible();
  await expect(alert).toContainText("Fayl soʻrovlari juda koʻp");
  await expect(page).toHaveURL(/\/reports\/sales/);
  await expect(page.locator("body")).not.toContainText("error.tooManyRequests");

  limited = false;
  const download = page.waitForEvent("download");
  await button.click();
  expect((await download).suggestedFilename()).toBe("savdo-hisoboti.xlsx");
});

test("Brauzer oynasida fayl xatosi — oʻqiladigan sahifa; API mijoziga — JSON", async ({ page, browser }) => {
  // Mavjud boʻlmagan buyurtma: xato haqiqiy serverdan, brauzer navigatsiyasi bilan
  const url = "/api/orders/999999999/invoice/pdf";
  await loginAs(page, "director.1", PASSWORD);
  const res = await page.goto(url);
  expect(res?.status()).toBe(404);
  expect(res?.headers()["content-type"]).toContain("text/html");
  expect(res?.headers()["cache-control"]).toContain("no-store");
  await expect(page.getByRole("heading", { name: "Faylni ochib boʻlmadi" })).toBeVisible();
  await expect(page.locator("body")).not.toContainText("error.notFound");
  expect((await page.request.get(url)).headers()["content-type"]).toContain("application/problem+json");

  const guest = await browser.newContext({ storageState: { cookies: [], origins: [] } });
  const tab = await guest.newPage();
  expect((await tab.goto(url))?.status()).toBe(401);
  await expect(tab.getByRole("heading", { name: "Sessiya tugagan" })).toBeVisible();
  await guest.close();
});
