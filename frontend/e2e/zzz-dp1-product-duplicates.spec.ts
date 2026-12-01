import { expect, test, type Page } from "@playwright/test";

/**
 * DP1 (egasi 01.12.2026): dublikat mahsulot serverda rad etiladi (normallashtirilgan nom + ishlab chiqaruvchi),
 * yangi mahsulotda shtrix-kod majburiy. Ikki rol: Direktor (ceo) va Xarid (buyer.1).
 */
const CEO = { login: process.env.E2E_CEO_LOGIN ?? "ceo", password: "Yangi-CEO-parol-2026" };
const BUYER = { login: "buyer.1", password: "Rol-parol-2026" };

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page, user: { login: string; password: string }) {
  await page.goto("/login");
  await field(page, "Login").fill(user.login);
  await field(page, "Parol").fill(user.password);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

async function csrf(page: Page) {
  await page.request.get("/api/auth/csrf");
  return decodeURIComponent((await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
}

async function existing(page: Page) {
  const res = await page.request.get("/api/products?q=Paracetamol%20E2E%20500");
  const body = (await res.json()) as { items: { id: number }[] };
  const id = body.items[0]!.id;
  return (await (await page.request.get(`/api/products/${id}`)).json()) as {
    id: number;
    manufacturer?: { id: number };
    unit: { id: number };
  };
}

function body(name: string, makerId: number | undefined, unitId: number, barcodes: string[]) {
  return { name, manufacturerId: makerId, unitId, barcodes, controlled: false, marked: false, prescription: false, vatRate: "12" };
}

test("DP1: Direktor — «PARACETAMOL e2e 500mg» dublikat sifatida rad etiladi, havola bilan", async ({ page }) => {
  await login(page, CEO);
  const p = await existing(page);
  const res = await page.request.post("/api/products", {
    headers: { "X-XSRF-TOKEN": await csrf(page) },
    data: body("PARACETAMOL  e2e 500mg", p.manufacturer?.id, p.unit.id, ["4780000000106"]),
  });
  expect(res.status()).toBe(409);
  const pd = (await res.json()) as { code: string; ref?: { type: string; id: number } };
  expect(pd.code).toBe("product.duplicateName");
  expect(pd.ref).toEqual({ type: "product", id: p.id });
  // Ehtimoliy dublikatlar sahifasi — Direktorga ochiq
  await page.goto("/products/duplicates");
  await expect(page.getByRole("heading", { level: 1, name: /Ehtimoliy dublikatlar/ })).toBeVisible();
});

test("DP1: Xarid — shtrix-kodsiz yangi mahsulot rad etiladi; dublikatlar roʻyxati yopiq", async ({ page }) => {
  await login(page, BUYER);
  const p = await existing(page);
  const res = await page.request.post("/api/products", {
    headers: { "X-XSRF-TOKEN": await csrf(page) },
    data: body(`DP1 shtrixsiz ${Date.now()}`, p.manufacturer?.id, p.unit.id, []),
  });
  expect(res.status()).toBe(400);
  expect(((await res.json()) as { code: string }).code).toBe("product.barcodeRequired");
  expect((await page.request.get("/api/products/possible-duplicates")).status()).toBe(403);
});
