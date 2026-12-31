import { test, expect, type Page } from "@playwright/test";
import { mkdirSync, writeFileSync } from "node:fs";
import { submitLogin } from "./login";

/**
 * Egasiga ko'rsatish uchun skrinshotlar (faqat «Demo skrinshotlar» workflow'ida, DEMO_SHOTS=1).
 * first-run.spec.ts yaratgan ma'lumotlar ustida CEO bilan asosiy sahifalarni suratga oladi.
 */
const OUT = process.env.DEMO_SHOTS_DIR ?? "/tmp/demo";
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";

const pages: [string, string][] = [
  ["/", "01-bosh-sahifa"],
  ["/orders", "02-orders"],
  ["/orders/new", "03-orders-new"],
  ["/approvals", "04-approvals"],
  ["/shipments", "05-shipments"],
  ["/receipts", "06-receipts"],
  ["/receipts/new", "07-receipts-new"],
  ["/stock", "08-stock"],
  ["/expiry", "09-expiry"],
  ["/transfers", "10-transfers"],
  ["/warehouse-transfers", "11-warehouse-transfers"],
  ["/zone-transfers", "12-zone-transfers"],
  ["/inventory-counts", "13-inventory-counts"],
  ["/inventory-counts/new", "14-inventory-counts-new"],
  ["/customer-returns", "15-customer-returns"],
  ["/write-offs", "16-write-offs"],
  ["/supplier-returns", "17-supplier-returns"],
  ["/opening", "18-opening"],
  ["/payments", "19-payments"],
  ["/payments/mt/new", "20-payments-mt-new"],
  ["/cash", "21-cash"],
  ["/cash/close", "22-cash-close"],
  ["/cash/ops/new", "23-cash-ops-new"],
  ["/bank", "24-bank"],
  ["/debts/customers", "25-debts-customers"],
  ["/debts/suppliers", "26-debts-suppliers"],
  ["/bonuses", "27-bonuses"],
  ["/reconciliations", "28-reconciliations"],
  ["/reconciliations/new", "29-reconciliations-new"],
  ["/products", "30-products"],
  ["/products/new", "31-products-new"],
  ["/customers", "32-customers"],
  ["/customers/new", "33-customers-new"],
  ["/suppliers", "34-suppliers"],
  ["/prices", "35-prices"],
  ["/dictionaries", "36-dictionaries"],
  ["/branch-sales", "37-branch-sales"],
  ["/reports", "38-reports"],
  ["/reports/sales", "39-reports-sales"],
  ["/reports/products", "40-reports-products"],
  ["/reports/expenses", "41-reports-expenses"],
  ["/reports/pickers", "42-reports-pickers"],
  ["/reports/markers", "43-reports-markers"],
  ["/company", "44-company"],
  ["/settings", "45-settings"],
  ["/settings/branches", "46-settings-branches"],
  ["/settings/warehouses", "47-settings-warehouses"],
  ["/settings/employees", "48-settings-employees"],
  ["/settings/roles", "49-settings-roles"],
  ["/settings/audit", "50-settings-audit"],
  ["/warehouse", "51-warehouse"],
  ["/picking", "52-picking"],
  ["/marking", "53-marking"],
  ["/driver", "54-driver"],
  ["/profile", "55-profile"],
  ["/orders/1", "60-buyurtma-karta"],
  ["/receipts/1", "61-kirim-hujjat"],
  ["/customer-returns/1", "62-qm-hujjat"],
  ["/write-offs/1", "63-hc-hujjat"],
  ["/supplier-returns/1", "64-qy-hujjat"],
  ["/inventory-counts/1", "65-in-hujjat"],
  ["/customers/1", "66-mijoz-karta"],
  ["/products/1", "67-mahsulot-karta"],
  ["/customer-returns/new", "70-qm-yangi"],
  ["/write-offs/new", "71-hc-yangi"],
  ["/supplier-returns/new", "72-qy-yangi"],
  ["/warehouse-transfers/new", "73-ok-yangi"],
  ["/warehouse-transfers/1", "74-ok-hujjat"],
  ["/warehouse-transfers/1/receive", "75-ok-qabul"],
  ["/zone-transfers/new", "76-zk-yangi"],
  ["/zone-transfers/1", "77-zk-hujjat"],
  ["/branch-sales/new", "78-fs-yangi"],
  ["/branch-sales/1", "79-fs-hujjat"],
  ["/cash/ops/1", "80-kassa-op"],
  ["/debts/advance/new?side=CUSTOMER&party=1&branch=1", "81-avans-yangi"],
  ["/debts/customers/1", "82-mijoz-qarz-karta"],
  ["/debts/suppliers/1", "83-yb-qarz-karta"],
  ["/inventory-counts/1/count", "84-in-sanoq"],
  ["/opening/goods/new", "85-bq-tovar-yangi"],
  ["/payments/yt/new", "86-yt-yangi"],
  ["/payments/mt/1", "87-mt-hujjat"],
  ["/prices/set", "88-narx-ornatish"],
  ["/prices/changes/1", "89-no-hujjat"],
  ["/products/import", "90-import"],
  ["/reconciliations/1", "91-akt-sverka"],
  ["/shipments/trips/1", "92-reys"],
  ["/suppliers/1", "93-yb-karta"],
  ["/suppliers/new", "94-yb-yangi"],
  ["/settings/employees/1", "95-xodim-karta"],
  ["/reports/returns", "96-hisobot-qaytarish"],
  ["/reports/supplier-goods", "97-hisobot-yb-tovar"],
  ["/products/1/edit", "98-mahsulot-tahrir"],
  ["/customers/1/edit", "99-mijoz-tahrir"],
  ["/orders?q=yoqmahsulotxyz", "a0-bosh-holat"],
  ["/customers/import", "a1-mijoz-import"],
  ["/suppliers/import", "a2-yb-import"],
  ["/sales-zones", "a3-savdo-zonalari"],
  ["/invoices", "a4-fakturalar"],
  ["/reserve-codes", "a5-zaxira-kodlar"],
  ["/reports/accountants", "a6-hisobot-buxgalter"],
  ["/reports/marking-codes", "a7-hisobot-markirovka"],
];

/** HF va TTN PDF'larini saqlaydi (mahalliy `pdftoppm` bilan koʻrish uchun). */
async function savePdfs(page: Page) {
  let hf = false;
  let ttn = false;
  for (let id = 1; id <= 15 && !(hf && ttn); id++) {
    for (const [kind, url] of [
      ["hf", `/api/orders/${id}/invoice/pdf`],
      ["ttn", `/api/orders/${id}/ttn/pdf`],
    ] as const) {
      if ((kind === "hf" && hf) || (kind === "ttn" && ttn)) continue;
      const res = await page.request.get(url).catch(() => null);
      if (!res?.ok() || !(res.headers()["content-type"] ?? "").includes("pdf")) continue;
      writeFileSync(`${OUT}/b0-${kind}-${id}.pdf`, await res.body());
      if (kind === "hf") hf = true;
      else ttn = true;
    }
  }
}

async function shot(page: Page, name: string) {
  await page.waitForLoadState("networkidle").catch(() => undefined);
  await page.waitForTimeout(600);
  await page.screenshot({ path: `${OUT}/${name}.jpg`, type: "jpeg", quality: 60 });
}

test.describe("demo skrinshotlar", () => {
  test.skip(!process.env.DEMO_SHOTS, "faqat demo workflow'ida");

  test("asosiy sahifalar", async ({ page }) => {
    test.setTimeout(600_000);
    mkdirSync(OUT, { recursive: true });
    await page.goto("/login");
    await shot(page, "00-login");
    await submitLogin(page, CEO_LOGIN, CEO_PASSWORD);
    await expect(page).not.toHaveURL(/\/login/);
    for (const [path, name] of pages) {
      await page.goto(path).catch(() => undefined);
      await shot(page, name);
    }
    await savePdfs(page);
  });

  test("rollar bosh sahifasi", async ({ browser, baseURL }) => {
    test.setTimeout(300_000);
    mkdirSync(OUT, { recursive: true });
    const roles: [string, string][] = [
      ["director.1", "Rol-parol-2026"],
      ["manager.1", "Rol-parol-2026"],
      ["operator.1", "Operator-parol-2026"],
      ["buyer.1", "Rol-parol-2026"],
      ["accountant.1", "Rol-parol-2026"],
      ["cashier.1", "Rol-parol-2026"],
      ["keeper.1", "Rol-parol-2026"],
      ["picker.1", "Rol-parol-2026"],
      ["marker.1", "Rol-parol-2026"],
      ["driver.1", "Rol-parol-2026"],
    ];
    for (const [login, password] of roles) {
      const ctx = await browser.newContext({ baseURL, viewport: { width: 1440, height: 900 } });
      const page = await ctx.newPage();
      await submitLogin(page, login, password);
      await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 15_000 }).catch(() => undefined);
      await shot(page, `rol-${login.replace(".1", "")}`);
      await ctx.close();
    }
  });
});
