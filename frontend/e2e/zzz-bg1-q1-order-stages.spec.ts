import { expect, test } from "@playwright/test";
import { loginAs } from "./login";

/** BG1 Q1 (egasi 26.11.2026): buyurtma bosqichlari bir qatorda yonma-yon, «Yana» menyusisiz; har birida soni va summasi. */
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";

test("BG1 Q1: barcha bosqichlar bir qatorda", async ({ page }) => {
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);

  await page.goto("/orders");
  const strip = page.getByTestId("status-strip");
  for (const name of ["Hammasi", "Qoralama", "Tasdiqlashda", "Navbatda", "Yigʻilmoqda", "Yuklanmoqda", "Yoʻlda", "Yetkazildi"]) {
    await expect(strip.getByRole("tab", { name: new RegExp(`^${name}`) })).toBeAttached();
  }
  await expect(strip.getByRole("button", { name: /^Yana/ })).toHaveCount(0);
  // bir qator: hamma tablar bir xil balandlikda (oʻrab ketmaydi)
  const tops = await strip.getByRole("tab").evaluateAll((els) => els.map((e) => Math.round(e.getBoundingClientRect().top)));
  expect(new Set(tops).size).toBe(1);
  await strip.getByRole("tab", { name: /^Yetkazildi/ }).click();
  await expect(strip.getByRole("tab", { name: /^Yetkazildi/ })).toHaveAttribute("aria-selected", "true");
  await expect(strip.getByRole("tab", { name: /^Yetkazildi/ })).toBeInViewport();
});
