import { expect, test, type Page } from "@playwright/test";

/**
 * V1Y-2 K4: «Muddat nazorati» — partiya qatoridagi amallar menyusi (Taʼminotchiga qaytarish / Chegirmaga qoʻyish / Karantinga /
 * Hisobdan chiqarish) mavjud «yangi hujjat» sahifalarini shu partiya bilan oldindan toʻldirib ochadi. Roʻyxat (/api/stock) —
 * soxta partiya bilan (ombor va zona — haqiqiy); hujjat yaratilmaydi (partiya zonada yoʻq — qator tanlanmaydi, qoldiq oʻzgarmaydi).
 * Foydalanuvchi — Bosh admin (ceo, barcha ruxsatlar).
 */
test.describe.configure({ mode: "serial" });

const CEO = { login: process.env.E2E_CEO_LOGIN ?? "ceo", password: "Yangi-CEO-parol-2026" };

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page) {
  await page.goto("/login");
  await field(page, "Login").fill(CEO.login);
  await field(page, "Parol").fill(CEO.password);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

type Zone = { id: number; name: string; type: string };
type Warehouse = { id: number; name: string; active: boolean; zones: Zone[] };

test("K4: muddat nazorati — partiya amallari oldindan toʻldirilgan hujjat sahifalariga olib boradi", async ({ page }) => {
  const errors: string[] = [];
  page.on("pageerror", (e) => errors.push(e.message));
  await login(page);

  const whs = (await (await page.request.get("/api/warehouses")).json()) as Warehouse[];
  const wh = whs.find((w) => w.active && w.zones.some((z) => z.type === "MAIN"));
  test.skip(!wh, "faol ombor yoʻq");
  const main = wh!.zones.find((z) => z.type === "MAIN")!;
  const quarantine = wh!.zones.find((z) => z.type === "QUARANTINE");

  const row = {
    batchId: 990001,
    batchNumber: "K4-E2E-01",
    bonus: false,
    daysLeft: -5,
    expiryDate: "2026-01-10",
    productCode: "K4E2E",
    productId: 990001,
    productName: "K4 sinov dorisi",
    qty: 40,
    reserved: 0,
    sellable: true,
    sourceType: "KR",
    receiptId: 990001,
    receiptNumber: "KR-K4-000001",
    supplier: "K4 Taʼminotchi",
    warehouse: wh!.name,
    warehouseId: wh!.id,
    zone: main.name,
    zoneId: main.id,
    zoneType: "MAIN",
  };
  await page.route(
    (url) => url.pathname === "/api/stock",
    (route) =>
      route.fulfill({ json: { items: [row], page: 0, size: 50, total: 1, totalQty: 40 }, headers: { "content-type": "application/json" } }),
  );

  const openMenu = async () => {
    await page.goto("/expiry");
    await expect(page.getByRole("cell", { name: /K4 sinov dorisi/ })).toBeVisible();
    await page.getByRole("button", { name: "Partiya amallari" }).click();
    await expect(page.getByRole("menu")).toBeVisible();
  };

  await openMenu();
  const items = page.getByRole("menuitem");
  // Muddati oʻtgan partiya — chegirma yoʻq; QY (kirimdan), karantin, hisobdan chiqarish bor
  await expect(items).toHaveText(["Taʼminotchiga qaytarish", "Karantinga", "Hisobdan chiqarish"]);

  // Hisobdan chiqarish → HC yangi hujjat: ombor, zona, partiya miqdori, sabab «Muddati oʻtgan»
  await page.getByRole("menuitem", { name: "Hisobdan chiqarish" }).click();
  await expect(page).toHaveURL(new RegExp(`/write-offs/new\\?wh=${wh!.id}&zone=${main.id}&batch=990001&qty=40&reason=EXPIRED`));
  await expect(page.getByText("Muddati oʻtgan").first()).toBeVisible();

  // Karantinga → ZK yangi hujjat: Qayerdan — partiya zonasi, Qayerga — omborning karantin zonasi
  await openMenu();
  await page.getByRole("menuitem", { name: "Karantinga" }).click();
  await expect(page).toHaveURL(new RegExp(`/zone-transfers/new\\?wh=${wh!.id}&from=${main.id}&toType=QUARANTINE`));
  if (quarantine) await expect(page.getByText(quarantine.name).first()).toBeVisible();
  // Partiya bu zonada yoʻq — qoralama avtomatik yaratilmaydi (sahifa yangi hujjatda qoladi)
  await page.waitForTimeout(1500);
  await expect(page).toHaveURL(/\/zone-transfers\/new\?/);

  // Taʼminotchiga qaytarish → QY yangi hujjat: kirim va taʼminotchi oldindan
  await openMenu();
  await page.getByRole("menuitem", { name: "Taʼminotchiga qaytarish" }).click();
  await expect(page).toHaveURL(/\/supplier-returns\/new\?receipt=990001&receiptNo=KR-K4-000001/);
  await expect(page.getByText("KR-K4-000001").first()).toBeVisible();

  // Hali yaroqli partiya — «Chegirmaga qoʻyish» → «Narx oʻrnatish» shu mahsulot qidiruvi bilan
  row.daysLeft = 20;
  row.expiryDate = "2027-01-04";
  await openMenu();
  await expect(items).toHaveText(["Taʼminotchiga qaytarish", "Chegirmaga qoʻyish", "Karantinga", "Hisobdan chiqarish"]);
  await page.getByRole("menuitem", { name: "Chegirmaga qoʻyish" }).click();
  await expect(page).toHaveURL(/\/prices\/set\?q=K4\+sinov\+dorisi/);

  expect(errors, errors.join("\n")).toEqual([]);
});
