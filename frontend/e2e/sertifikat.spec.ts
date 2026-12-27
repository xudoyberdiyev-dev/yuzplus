import { expect, request, test, type APIRequestContext, type Locator, type Page } from "@playwright/test";
import { loginAs } from "./login";

/**
 * SERT (egasi 27.12.2026): «Sertifikatlar» — kalit oʻchiq (menyu, sahifa va API yopiq) → kalit yoqiq: kirim partiyasi roʻyxatga
 * avtomatik tushgan, Ombor mudiri sertifikat yuklaydi, almashtiradi (eskisi tarixda), faqat koʻrish ruxsati borda yuklash yoʻq.
 * `roles-chain` dagi KR-X1 partiyasi (Paracetamol E2E) va xodimlardan foydalanadi. Kalit oxirida (yiqilsa ham) oʻchiriladi.
 */
test.describe.configure({ mode: "serial" });

const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const CEO = { login: process.env.E2E_CEO_LOGIN ?? "ceo", password: "Yangi-CEO-parol-2026" };
const PASSWORD = "Rol-parol-2026";
const BATCH = "KR-X1";
const FIRST = "UZ-E2E-0001";
const SECOND = "UZ-E2E-0002";
const PDF = Buffer.from("%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n");

async function xsrf(ctx: APIRequestContext) {
  return decodeURIComponent((await ctx.storageState()).cookies.find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
}

/** Kalit holati (CEO, API): standart — oʻchiq. */
async function setNewFeatures(enabled: boolean) {
  const ctx = await request.newContext({ baseURL: BASE });
  await ctx.get("/api/auth/csrf");
  const r = await ctx.post("/api/auth/login", { headers: { "X-XSRF-TOKEN": await xsrf(ctx) }, data: CEO });
  expect(r.ok(), `CEO kirishi: ${r.status()}`).toBeTruthy();
  await ctx.get("/api/auth/csrf");
  const p = await ctx.put("/api/settings/features/new_features", { headers: { "X-XSRF-TOKEN": await xsrf(ctx) }, data: { enabled } });
  expect(p.ok(), `kalit → ${enabled}: ${p.status()} ${await p.text()}`).toBeTruthy();
  await ctx.dispose();
}

/** Toshkent sanasi + `days`, KK.OO.YYYY. */
function day(days: number): string {
  const [y, m, d] = new Date(Date.now() + 5 * 3_600_000 + days * 86_400_000).toISOString().slice(0, 10).split("-");
  return `${d}.${m}.${y}`;
}

const field = (scope: Page | Locator, label: string) => scope.getByLabel(new RegExp(`^${label}\\s*\\*?$`));
const row = (page: Page) => page.getByRole("row", { name: new RegExp(BATCH) });

async function openList(page: Page) {
  await page.goto("/certificates");
  await expect(page.getByRole("heading", { name: "Sertifikatlar", level: 1 }).first()).toBeVisible();
  await page.getByPlaceholder("Dori, partiya yoki sertifikat raqami").fill(BATCH);
  await expect(page).toHaveURL(new RegExp(`q=${BATCH}`));
  // Qoldiq boshqa testlarda sotilgan boʻlishi mumkin — qoldigʻi yoʻqlar ham
  await page.getByRole("combobox", { name: "Qoldiq", exact: true }).click();
  await page.getByRole("option", { name: "Qoldigʻi yoʻqlar ham" }).click();
  await expect(page).toHaveURL(/stock=all/);
  await expect(row(page)).toHaveCount(1);
}

async function fill(dlg: Locator, number: string, validDays: number) {
  await field(dlg, "Sertifikat raqami").fill(number);
  await field(dlg, "Kim bergan").fill("Sinov markazi E2E");
  await field(dlg, "Berilgan sana").fill(day(-30));
  await field(dlg, "Amal qilish muddati").fill(day(validDays));
}

test.afterAll(async () => {
  await setNewFeatures(false);
});

test("Kalit oʻchiq: menyuda yoʻq, sahifa «Ruxsat yoʻq», API — 403", async ({ page }) => {
  await setNewFeatures(false);
  await loginAs(page, CEO.login, CEO.password);
  await expect(page.locator('a[href="/stock"]').first()).toBeAttached();
  await expect(page.locator('a[href="/certificates"]')).toHaveCount(0);
  await page.goto("/certificates");
  await expect(page.getByText("Ruxsat yoʻq")).toBeVisible();
  const r = await page.request.get("/api/certificates");
  expect(r.status()).toBe(403);
  expect(((await r.json()) as { code?: string }).code).toBe("feature.off");
});

test("Ombor mudiri: kirim partiyasi roʻyxatda, sertifikat yuklaydi — «10 kun qoldi»", async ({ page }) => {
  await setNewFeatures(true);
  await loginAs(page, "keeper.1", PASSWORD);
  await expect(page.locator('a[href="/certificates"]').first()).toBeAttached();
  await openList(page);
  await expect(row(page)).toContainText("Sertifikat yoʻq");
  await row(page)
    .getByRole("button", { name: /^Yuklash/ })
    .click();

  const dlg = page.getByRole("dialog", { name: "Sertifikat yuklash" });
  await expect(dlg.getByText(BATCH).first()).toBeVisible();
  await dlg.getByRole("button", { name: "Saqlash" }).click();
  await expect(dlg.getByText("Fayl tanlanmagan. Sertifikat faylini yuklang.")).toBeVisible();

  await fill(dlg, FIRST, 10);
  // Nomi PDF, mazmuni emas — server rad etadi, oyna ochiq qoladi
  const input = dlg.getByTestId("certificate-file");
  await input.setInputFiles({ name: "soxta.pdf", mimeType: "application/pdf", buffer: Buffer.from("MZ soxta") });
  const [bad] = await Promise.all([
    page.waitForResponse((r) => r.url().endsWith("/api/certificates") && r.request().method() === "POST"),
    dlg.getByRole("button", { name: "Saqlash" }).click(),
  ]);
  expect(bad.status()).toBe(400);
  expect(((await bad.json()) as { code?: string }).code).toBe("certificate.fileType");
  await expect(dlg.getByRole("button", { name: "Saqlash" })).toBeEnabled();

  await input.setInputFiles({ name: "sertifikat-e2e.pdf", mimeType: "application/pdf", buffer: PDF });
  await dlg.getByRole("button", { name: "Saqlash" }).dblclick();
  await expect(dlg).toBeHidden();
  await expect(row(page)).toContainText("10 kun qoldi");
  await expect(row(page)).toContainText(`№ ${FIRST}`);
  await page.getByRole("tab", { name: /^Muddati yaqin/ }).click();
  await expect(row(page)).toHaveCount(1);
});

test("Almashtirish: yangisi «Bor», eskisi tarixda, fayl ochiladi", async ({ page }) => {
  await loginAs(page, "keeper.1", PASSWORD);
  await openList(page);
  await row(page)
    .getByRole("button", { name: /^Koʻrish/ })
    .click();
  await page.getByRole("dialog").getByRole("button", { name: "Almashtirish" }).click();
  const dlg = page.getByRole("dialog", { name: "Sertifikatni almashtirish" });
  await expect(dlg.getByText(`Saqlansa, eskisi tarixga oʻtadi: № ${FIRST}.`)).toBeVisible();
  await fill(dlg, SECOND, 700);
  await dlg.getByTestId("certificate-file").setInputFiles({ name: "yangi.pdf", mimeType: "application/pdf", buffer: PDF });
  await dlg.getByRole("button", { name: "Saqlash" }).click();
  await expect(dlg).toBeHidden();
  await expect(row(page)).toContainText(`№ ${SECOND}`);

  await row(page)
    .getByRole("button", { name: /^Koʻrish/ })
    .click();
  const card = page.getByRole("dialog");
  await expect(card.getByText(`№ ${FIRST}`)).toBeVisible();
  await expect(card.getByText(/^Almashtirdi: .*Omborov/)).toBeVisible();
  const links = card.getByRole("link", { name: "Ochish" });
  await expect(links).toHaveCount(2);
  for (const link of await links.all()) {
    const file = await page.request.get((await link.getAttribute("href"))!);
    expect(file.status()).toBe(200);
    expect(file.headers()["content-type"]).toContain("application/pdf");
    expect(Buffer.compare(await file.body(), PDF)).toBe(0);
  }
});

test("Xarid (faqat koʻrish): roʻyxat ochiq, yuklash tugmasi yoʻq, API ham rad etadi", async ({ page }) => {
  await loginAs(page, "buyer.1", PASSWORD);
  await openList(page);
  await expect(row(page)).toContainText(`№ ${SECOND}`);
  await expect(page.getByRole("button", { name: /yuklash/i })).toHaveCount(0);
  await page.request.get("/api/auth/csrf");
  const token = decodeURIComponent((await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
  const r = await page.request.post("/api/certificates", {
    headers: { "X-XSRF-TOKEN": token },
    multipart: { productId: "1", batchId: "1", number: "X", issuer: "X", issuedOn: "2026-01-01", validUntil: "2027-01-01" },
  });
  expect(r.status()).toBe(403);
});
