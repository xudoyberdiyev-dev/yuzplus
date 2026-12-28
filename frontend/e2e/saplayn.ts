import { expect, type Page } from "@playwright/test";

/**
 * O10a: kodlar boʻlsa — Excelʼga chiqarish → «Saplaynʼda tekshirdim» → yakunlash.
 *
 * Beqarorlik sababi (CI 51684387711): belgi aynan oxirgi yuklab olingan faylga bogʻlangan (`verifiedFor === exportedAt`).
 * Yuklab olish hodisasi fayl berilganda keladi, «mening markirovkam» esa undan keyin qayta oʻqiladi. Qayta markirovkada
 * (yigʻishga qaytarilgandan keyin) eski «Yuklab olindi» vaqti ekranda turadi — belgi eski vaqtga qoʻyilib, qayta oʻqish
 * yangi vaqtni olib kelgach oʻzi tushib qolardi va «yakunlash» oʻchiq qolardi. Shuning uchun eksport tugmasi band
 * (`aria-busy`) holatidan chiqishi — qayta oʻqish tugagani — kutiladi, belgi va yoqilgan tugma tekshiriladi.
 */
export async function saplaynFinish(page: Page): Promise<void> {
  const finish = page.getByRole("button", { name: "Saplaynʼda tekshirildi — yakunlash" });
  const region = page.getByRole("region", { name: "Saplayn tekshiruvi" });
  const check = page.getByRole("checkbox", { name: /Saplaynʼda tekshirdim/ });
  await expect(finish).toBeDisabled();
  const download = page.waitForEvent("download");
  await region.getByRole("button", { name: "Excelʼga chiqarish" }).click();
  expect((await download).suggestedFilename()).toMatch(/^saplayn-.*\.xlsx$/);
  // Band tugmaning nomi yashiringan (spinner) — shuning uchun boʻlim ichidagi band tugmalar soni kutiladi
  await expect(region.locator('button[aria-busy="true"]')).toHaveCount(0);
  await expect(page.getByText(/^Yuklab olindi:/)).toBeVisible();
  await check.check();
  await expect(check).toBeChecked();
  await expect(finish).toBeEnabled();
  await finish.click();
}
