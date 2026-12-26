import { expect, type Page } from "@playwright/test";

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

/**
 * Barqaror kirish (rollar almashadigan e2e lar uchun).
 *
 * Beqarorlik sababi (26.12): kirish formasi gidratsiyadan keyin `setTimeout(0)` da «Loginni eslab qolish» qiymatini
 * (localStorage, cookie emas — `clearCookies` uni oʻchirmaydi) Login maydoniga qoʻyadi va fokusni Parol/Login ga oʻtkazadi.
 * Playwright maydonni gidratsiyadan OLDIN toʻldirsa, yozilgan qiymat yoʻqolib, oldingi foydalanuvchi logini qoladi; barcha
 * rollarning paroli bir xil boʻlgani uchun kirish muvaffaqiyatli oʻtadi — lekin OLDINGI rol nomidan (masalan, picker.1 oʻrniga
 * keeper.1) va keyingi qadam «Ruxsat yoʻq» da 120 s kutib yiqiladi.
 *
 * Shuning uchun: (1) eslab qolingan login oʻchiriladi, (2) forma gidratsiyalanib fokus qoʻyilishi kutiladi,
 * (3) toʻldirilgan qiymatlar tekshiriladi, (4) kirgandan keyin sessiya haqiqatan shu login ekanligi API orqali tekshiriladi.
 */
export async function loginAs(page: Page, login: string, password: string): Promise<void> {
  await page.context().clearCookies();
  await page.goto("/login");
  await page.evaluate(() => window.localStorage.removeItem("yuzplus-login-remember"));
  // Gidratsiya belgisi: forma effekti Login yoki Parol maydoniga fokus qoʻyadi
  await expect(page.locator("input:focus")).toHaveCount(1);
  const loginField = field(page, "Login");
  const passwordField = field(page, "Parol");
  await loginField.fill(login);
  await passwordField.fill(password);
  await expect(loginField).toHaveValue(login);
  await expect(passwordField).toHaveValue(password);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
  await expect
    .poll(
      async () => {
        const res = await page.request.get("/api/auth/me");
        if (!res.ok()) return `HTTP ${res.status()}`;
        const me = (await res.json()) as { login?: string };
        return (me.login ?? "").toLowerCase();
      },
      { message: `sessiya ${login} nomidan boʻlishi kerak` },
    )
    .toBe(login.toLowerCase());
}
