import { expect, test, type Page } from "@playwright/test";

/**
 * V1Y-1: mahsulotning ixtiyoriy «Xalqaro nomi (MNN)» maydoni. Direktor shaklda MNN yozadi → kartada koʻrinadi →
 * mahsulotlar roʻyxatida MNN boʻyicha qidiruv topadi, MNN nom ostida kulrang matn. Maʼlumot first-run va roles-chain dan keyin bor.
 */
test.describe.configure({ mode: "serial" });

const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const MNN = "Metamizolum E2E";

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page) {
  await page.context().clearCookies();
  await page.goto("/login");
  await field(page, "Login").fill(CEO_LOGIN);
  await field(page, "Parol").fill(CEO_PASSWORD);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

test("V1Y-1: mahsulotga MNN yozish → roʻyxatda MNN boʻyicha qidiruv", async ({ page }) => {
  await login(page);
  const res = await page.request.get("/api/products?q=Paracetamol%20E2E%20500");
  expect(res.ok()).toBeTruthy();
  const id = ((await res.json()) as { items: { id: number }[] }).items[0]?.id;
  expect(id).toBeTruthy();

  await page.goto(`/products/${id}/edit`);
  const mnn = field(page, "Xalqaro nomi (MNN)");
  await expect(mnn).toBeVisible();
  await mnn.fill(MNN);
  await page.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(page.getByText("Mahsulot saqlandi")).toBeVisible();
  await expect(page.getByText(MNN).first()).toBeVisible();

  // Roʻyxat: nomda yoʻq soʻz (MNN) boʻyicha topiladi, kirillda ham
  await page.goto("/products?q=metamizolum");
  await expect(page.getByRole("cell", { name: /Paracetamol E2E 500 mg/ })).toBeVisible();
  await expect(page.getByTestId("product-mnn").first()).toHaveText(MNN);
  const cyr = await page.request.get(`/api/products?q=${encodeURIComponent("метамизолум")}`);
  expect(((await cyr.json()) as { items: { id: number; mnn?: string }[] }).items.map((i) => i.id)).toContain(id);
});
