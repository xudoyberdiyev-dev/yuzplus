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
 * 27.12: xuddi shu poyga teskari tomondan ham — `fill` avval Login maydoniga fokus qoʻyadi, harflar kelguncha forma eslab
 * qolingan loginni qoʻyib fokusni Parolga koʻchirardi va yozilgan login Parolga tushardi (forma tuzatildi: foydalanuvchi
 * fokuslagan maydonga tegilmaydi). Shunga qaramay e2e lar faqat shu yordamchilar orqali kiradi.
 *
 * Shuning uchun: (1) eslab qolingan login oʻchiriladi, (2) forma gidratsiyalanib fokus qoʻyilishi kutiladi,
 * (3) toʻldirilgan qiymatlar tekshiriladi, (4) kirgandan keyin sessiya haqiqatan shu login ekanligi API orqali tekshiriladi.
 */
export type SubmitLoginOptions = {
  /** Cookie'lar saqlansin (masalan, test oldindan `YUZPLUS_LOCALE` qoʻygan boʻlsa). Standart: oʻchiriladi (eski sessiya qolmasin). */
  keepCookies?: boolean;
  /** Boshqa til uchun maydon va tugma nomlari (standart: uz-Latn «Login», «Parol», «Kirish»). */
  labels?: { login: string; password: string; submit: string };
};

/**
 * Kirish formasini barqaror toʻldirib yuboradi (1–3-qadamlar), natijani tekshirmaydi — vaqtinchalik parol (/password),
 * notoʻgʻri parol va h.k. uchun. Oddiy kirish uchun `loginAs`.
 */
export async function submitLogin(page: Page, login: string, password: string, options: SubmitLoginOptions = {}): Promise<void> {
  const labels = options.labels ?? { login: "Login", password: "Parol", submit: "Kirish" };
  if (!options.keepCookies) await page.context().clearCookies();
  await page.goto("/login");
  await page.evaluate(() => window.localStorage.removeItem("yuzplus-login-remember"));
  // Gidratsiya belgisi: forma effekti Login yoki Parol maydoniga fokus qoʻyadi
  await expect(page.locator("input:focus")).toHaveCount(1);
  const loginField = field(page, labels.login);
  const passwordField = field(page, labels.password);
  await loginField.fill(login);
  await passwordField.fill(password);
  await expect(loginField).toHaveValue(login);
  await expect(passwordField).toHaveValue(password);
  await page.getByRole("button", { name: labels.submit, exact: true }).click();
}

/** Barqaror kirish + bosh sahifa + sessiya shu login nomidan (API orqali). */
export async function loginAs(page: Page, login: string, password: string, options: SubmitLoginOptions = {}): Promise<void> {
  await submitLogin(page, login, password, options);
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

/** Birinchi kirish: vaqtinchalik parol → doimiy parol → bosh sahifa. */
export async function firstLoginAs(page: Page, login: string, tempPassword: string, newPassword: string): Promise<void> {
  await submitLogin(page, login, tempPassword);
  await expect(page).toHaveURL(/\/password/);
  await field(page, "Yangi parol").fill(newPassword);
  await field(page, "Yangi parolni takrorlang").fill(newPassword);
  await page.getByRole("button", { name: "Parolni saqlash" }).click();
  await page.getByRole("button", { name: "Davom etish" }).click();
  await expect(page).toHaveURL(/\/$/);
}
