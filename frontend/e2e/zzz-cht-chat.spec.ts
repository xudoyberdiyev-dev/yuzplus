import { expect, test, type Page } from "@playwright/test";

/**
 * CHT (egasi 11.12.2026): buyurtma kartasida «Izohlar» — @belgilash bilan izoh → belgilangan xodimga bildirishnoma;
 * suhbatda javob berish (iqtibos) va xabarlarda qidirish. Maʼlumot roles-chain dan keyin bor (ceo, picker.1, buyurtmalar).
 */
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const PICKER_PASSWORD = "Rol-parol-2026";

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page, login: string, password: string) {
  await page.context().clearCookies();
  await page.goto("/login");
  await field(page, "Login").fill(login);
  await field(page, "Parol").fill(password);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

test("CHT: buyurtma izohi + @belgilash → bildirishnoma; javob va qidiruv", async ({ page }) => {
  const word = `sitramon${Date.now() % 100000}`;
  await login(page, CEO_LOGIN, CEO_PASSWORD);
  const res = await page.request.get("/api/orders?size=5");
  expect(res.ok()).toBeTruthy();
  const items = ((await res.json()) as { items: { id: number; number: string }[] }).items;
  test.skip(items.length === 0, "buyurtma yoʻq");
  const order = items[0];

  // 1) Izoh: @ → xodim tanlash
  await page.goto(`/orders/${order.id}?tab=comments`);
  const comments = page.getByTestId("doc-comments");
  await expect(comments).toBeVisible();
  const box = comments.getByRole("textbox");
  await box.fill(`Iltimos tekshiring ${word} @Yus`);
  await page
    .getByRole("option", { name: /Yusuf Yigʻuvchiyev/ })
    .first()
    .click();
  await box.press("End");
  await box.pressSequentially("ertaga");
  await comments.getByRole("button", { name: "Yuborish" }).click();
  await expect(comments.getByText(word)).toBeVisible();
  await expect(comments.getByText(/@Yusuf Yigʻuvchiyev/)).toBeVisible();
  await expect(page.getByRole("tab", { name: /Izohlar · \d+/ })).toBeVisible();

  // 2) Javob berish
  await comments.getByText(word).hover();
  await comments.getByRole("button", { name: "Javob berish" }).first().click();
  await expect(comments.getByTestId("reply-bar")).toBeVisible();
  await box.fill("Javob E2E");
  await comments.getByRole("button", { name: "Yuborish" }).click();
  await expect(comments.getByTestId("reply-quote").filter({ hasText: word })).toBeVisible();

  // 3) Qidiruv: «Xabarlar» sahifasida — izohdagi soʻz topiladi, bosilsa — suhbat ochiladi
  await page.goto("/messages");
  await page.getByRole("searchbox", { name: "Qidirish" }).fill(word);
  const hits = page.getByTestId("search-hits");
  await expect(hits).toBeVisible();
  await hits.getByRole("button").first().click();
  await expect(page).toHaveURL(/thread=\d+&m=\d+|m=\d+.*thread=\d+/);
  await expect(page.getByTestId("message-list").getByText(word).first()).toBeVisible();

  // 4) Belgilangan xodim — bildirishnoma
  await login(page, "picker.1", PICKER_PASSWORD);
  await page.getByRole("button", { name: /^Bildirishnomalar/ }).click();
  await expect(page.getByText(/sizni belgiladi/).first()).toBeVisible();
});
