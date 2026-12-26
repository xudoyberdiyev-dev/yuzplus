import { expect, test } from "@playwright/test";
import { loginAs } from "./login";

/**
 * BQ1 (egasi 21.11.2026): Boshlangʻich qoldiq → «SmartUp dan koʻchirish» → shablon (4 varaq) → tekshirish. Shablondagi namuna
 * mahsulotlar va kontragentlar bazada yoʻq — xatolar varaq va qator bilan koʻrsatiladi, «Qoralamalarni yaratish» chiqmaydi.
 * Toʻgʻri fayl bilan yaratish va oʻtkazish — `OpeningImportIT`.
 */
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";

test("BQ1: SmartUp faylini tekshirish — shablon va xatolar", async ({ page }) => {
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);

  const template = await page.request.get("/api/opening-import/template");
  expect(template.ok()).toBe(true);
  const bytes = await template.body();

  await page.goto("/opening");
  await page.getByRole("button", { name: "SmartUp dan koʻchirish" }).click();
  const dialog = page.getByRole("dialog", { name: /SmartUp dan koʻchirish/ });
  await expect(dialog.getByRole("link", { name: /Shablonni yuklab olish/ })).toBeVisible();
  await dialog.getByLabel("Faylni tanlash").setInputFiles({
    name: "smartup.xlsx",
    mimeType: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    buffer: bytes,
  });
  await dialog.getByRole("button", { name: "Faylni tekshirish" }).click();

  await expect(dialog.getByText(/ta xato — hech narsa yaratilmaydi/)).toBeVisible();
  // Namuna qatorlar: ombor / mahsulot / kontragent bazada yoʻq — har biri varaq va qator bilan
  await expect(dialog.getByRole("listitem").filter({ hasText: "Tovar · 3-qator" })).toContainText("topilmadi");
  await expect(dialog.getByRole("listitem").filter({ hasText: "YB qarzi · 3-qator" })).toContainText("Kontragent topilmadi");
  await expect(dialog.getByRole("button", { name: "Xatolarni Excel uchun yuklab olish" })).toBeVisible();
  await expect(dialog.getByRole("button", { name: "Qoralamalarni yaratish" })).toHaveCount(0);
});
