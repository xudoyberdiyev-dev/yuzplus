import { expect, test, type Page } from "@playwright/test";

/**
 * Q12-3 / Q12-4 (egasi 12.12.2026): pulga oid tasdiqlar — faqat Direktor va Bosh administrator.
 * Kassa kunini yopish: «Yopilmoqda» holati, Direktor tasdiqlaydi / sabab bilan rad etadi, Filial rahbari faqat koʻradi.
 * Kassa maʼlumotlari brauzerda soxtalashtiriladi (page.route) — e2e bazasida haqiqiy kassa kuni yopilmaydi (keyingi testlar
 * bugungi kassaga yozadi). Server mantigʻi (403, trigger, parallel tasdiq) — CashIT, PaymentIT, RoleMatrixIT.
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page, login: string) {
  await page.context().clearCookies();
  await page.goto("/login");
  await field(page, "Login").fill(login);
  await field(page, "Parol").fill(PASSWORD);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

const ACCT = 990777;
const DAY = "2026-12-11";

const ACCOUNT = {
  id: ACCT,
  branchId: 1,
  branchName: "Toshkent",
  kind: "CASH",
  code: "K-990",
  name: "Sinov kassa",
  active: true,
  balance: "1350350.50",
  cashierId: null,
  cashierName: null,
};

const PREVIEW = {
  accountId: ACCT,
  account: "Sinov kassa",
  closeDate: DAY,
  lastClosed: "2026-12-10",
  expected: "1350350.50",
  income: "100000.00",
  expense: "0.00",
  pendingOps: 0,
  nominals: [200000, 100000, 50000, 20000, 10000, 5000, 2000, 1000, 500, 200, 100, 50],
  tolerance: "0.00",
  pendingCloseId: 5501,
};

function close(status: "PENDING" | "CLOSED" | "REJECTED") {
  return {
    id: 5501,
    accountId: ACCT,
    account: "Sinov kassa",
    closeDate: DAY,
    expected: "1350350.50",
    counted: "1350000.00",
    diff: "-350.50",
    denominations: [
      { nominal: 200000, count: 6 },
      { nominal: 50000, count: 3 },
    ],
    note: "Mayda pul yoʻq",
    correctionNumber: status === "CLOSED" ? "KO-TSH-009901" : null,
    closedBy: "Komila Kassirova",
    closedAt: "2026-12-11T13:00:00Z",
    approvedBy: status === "CLOSED" ? "Dilshod Direktorov" : null,
    status,
    decidedAt: status === "PENDING" ? null : "2026-12-11T13:10:00Z",
    rejectedBy: status === "REJECTED" ? "Dilshod Direktorov" : null,
    rejectReason: status === "REJECTED" ? "Qayta sanang" : null,
  };
}

async function mockCash(page: Page, state: { status: "PENDING" | "CLOSED" | "REJECTED" }, sent: { url: string; body: unknown }[]) {
  await page.route(/\/api\/money-accounts\/all(\?|$)/, (r) => r.fulfill({ json: [ACCOUNT] }));
  await page.route(/\/api\/cash-close\/preview/, (r) => r.fulfill({ json: PREVIEW }));
  await page.route(/\/api\/cash-close\/5501\/(approve|reject)/, async (r) => {
    sent.push({ url: r.request().url(), body: r.request().postDataJSON() as unknown });
    state.status = r.request().url().endsWith("/approve") ? "CLOSED" : "REJECTED";
    await r.fulfill({ json: close(state.status) });
  });
  await page.route(/\/api\/cash-close\?/, (r) => r.fulfill({ json: [close(state.status)] }));
}

test("Q12-3: Direktor «Yopilmoqda» kunni sabab bilan rad etadi, keyin tasdiqlaydi", async ({ page }) => {
  await login(page, "director.1");
  const sent: { url: string; body: unknown }[] = [];
  const state = { status: "PENDING" as "PENDING" | "CLOSED" | "REJECTED" };
  await mockCash(page, state, sent);
  await page.goto(`/cash/close?acct=${ACCT}&date=${DAY}`);
  await expect(page.getByText("Kun yopilmoqda").first()).toBeVisible();
  await expect(page.getByText("Sanoqni tekshirib, tasdiqlang yoki sabab bilan rad eting")).toBeVisible();

  // Rad etish — sabab majburiy
  await page.getByRole("button", { name: "Rad etish" }).first().click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByRole("button", { name: "Rad etish" })).toBeDisabled();
  await dialog.locator("textarea").fill("Qayta sanang");
  await dialog.getByRole("button", { name: "Rad etish" }).click();
  await expect.poll(() => sent.length).toBe(1);
  expect(sent[0].url).toContain("/reject");
  expect(sent[0].body).toEqual({ reason: "Qayta sanang" });
  await expect(page.getByText("Oldingi sanoq rad etildi — Dilshod Direktorov")).toBeVisible();

  // Qayta «Yopilmoqda» → tasdiqlash
  state.status = "PENDING";
  await page.reload();
  await page.getByRole("button", { name: "Tasdiqlash" }).click();
  await expect.poll(() => sent.length).toBe(2);
  expect(sent[1].url).toContain("/approve");
  await expect(page.getByText("Tasdiqladi: Dilshod Direktorov")).toBeVisible();
  await expect(page.getByText(/KO-TSH-009901/)).toBeVisible();
});

test("Q12-3/Q12-4: Filial rahbari «Yopilmoqda» kunni koʻradi, lekin tasdiqlay olmaydi; pul tasdigʻi API — 403", async ({ page }) => {
  await login(page, "manager.1");
  const sent: { url: string; body: unknown }[] = [];
  await mockCash(page, { status: "PENDING" }, sent);
  await page.goto(`/cash/close?acct=${ACCT}&date=${DAY}`);
  await expect(page.getByText("Kun yopilmoqda").first()).toBeVisible();
  await expect(page.getByText(/Direktor yoki Bosh administrator tasdiqlaydi/)).toBeVisible();
  await expect(page.getByRole("button", { name: "Tasdiqlash" })).toHaveCount(0);
  await expect(page.getByRole("button", { name: "Kunni yopish" })).toHaveCount(0);

  await page.unrouteAll({ behavior: "ignoreErrors" });
  await page.request.get("/api/auth/csrf");
  const xsrf = decodeURIComponent((await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
  for (const url of ["/api/cash-ops/1/approve", "/api/payments/supplier/1/approve", "/api/cash-close/1/approve"]) {
    const res = await page.request.post(url, { headers: { "X-XSRF-TOKEN": xsrf }, data: {} });
    expect(res.status(), url).toBe(403);
  }
  const pending = await page.request.get("/api/cash-close/pending");
  expect(pending.status()).toBe(403);
});

test("Q12-1: qatʼiy navbat yoqilgan — markirovkachi roʻyxatdan tanlamaydi, «Keyingisini olish»", async ({ page }) => {
  await login(page, "marker.1");
  await page.route(/\/api\/marking\/mode/, (r) => r.fulfill({ json: { strict: true, waiting: 3, urgent: 1, assignedToMe: 1 } }));
  await page.route(/\/api\/marking\/mine/, (r) => r.fulfill({ status: 204, body: "" }));
  // TZ5-3: sahifa ochilganda rejim va faol ish yigʻma /api/marking/panel dan keladi — navbat haqiqiy, rejim/faol ish soxta
  await page.route(/\/api\/marking\/panel/, async (r) => {
    const real = (await (await r.fetch()).json()) as Record<string, unknown>;
    await r.fulfill({ json: { ...real, mine: null, mode: { strict: true, waiting: 3, urgent: 1, assignedToMe: 1 } } });
  });
  let asked = 0;
  await page.route(/\/api\/marking\/next/, async (r) => {
    asked++;
    await r.fulfill({
      status: 409,
      contentType: "application/problem+json",
      json: { status: 409, code: "marking.queueEmpty", detail: "Markirovka navbatida boshlanmagan buyurtma yoʻq." },
    });
  });
  await page.goto("/marking");
  await page.getByRole("tab", { name: /Navbat/ }).click();
  await expect(page.getByText("Navbatda: 3 ta")).toBeVisible();
  await expect(page.getByText("Shoshilinch: 1 ta")).toBeVisible();
  await expect(page.getByText("Sizga navbatsiz berilgan: 1 ta")).toBeVisible();
  await expect(page.getByRole("button", { name: "Markirovkani boshlash" })).toHaveCount(0);
  await page.getByRole("button", { name: "Keyingisini olish" }).click();
  await expect.poll(() => asked).toBe(1);
  await expect(page.getByText("Markirovka navbatida boshlanmagan buyurtma yoʻq.")).toBeVisible();
});
