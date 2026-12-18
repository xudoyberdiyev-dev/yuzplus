import { expect, test, type Page, type Route } from "@playwright/test";

/**
 * KOʻCH-6 (docs/v2/KOCH-reja.md): Koʻchish ustasi — manba → fayl → tekshirish → qoʻllash (qoralama) → solishtirish.
 * «Yangi imkoniyatlar» kaliti kompaniya boʻyicha — boshqa e2e testlarga taʼsir qilmasligi uchun kalit faqat brauzerda yoqiladi
 * (`/api/shell`, `/api/auth/me` javobiga qoʻshiladi), `/api/migration/*` javoblari mock. Faylni oʻqish (`/api/products/import/read`)
 * — haqiqiy server. Server tomoni (bitta tranzaksiya, parallel, rollback, solishtirish arifmetikasi) — MigrationIT.
 */
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

/** Kalitni faqat shu brauzerda yoqadi (server javobini oʻzgartirib). */
async function enableNewFeatures(page: Page) {
  const add = (me: { features?: string[] } | null | undefined) => {
    if (me) me.features = Array.from(new Set([...(me.features ?? []), "new_features"]));
  };
  await page.route(
    (url) => url.pathname === "/api/shell" || url.pathname === "/api/auth/me",
    async (route) => {
      const res = await route.fetch();
      if (!res.ok()) return route.fulfill({ response: res });
      const body = await res.json();
      add(route.request().url().includes("/api/shell") ? body.me : body);
      await route.fulfill({ response: res, json: body });
    },
  );
}

const RUN_ID = 9001;
const NOW = "2026-12-19T05:00:00Z";

function runRow(status: "CHECKED" | "APPLIED") {
  return {
    id: RUN_ID,
    createdAt: NOW,
    createdBy: "Direktor",
    files: ["koch.xlsx"],
    openingDate: "2026-12-01",
    source: "TEMPLATE",
    status,
    summary: { opening: [], sheets: [] },
  };
}

/** `/api/migration/*` mock: tekshirish → qoralama → solishtirish. */
async function mockMigration(page: Page, state: { applied: boolean; applyMode?: string }) {
  await page.route(
    (url) => url.pathname.startsWith("/api/migration/"),
    async (route: Route) => {
      const req = route.request();
      const path = new URL(req.url()).pathname;
      const method = req.method();
      if (path === "/api/migration/runs" && method === "GET") return route.fulfill({ json: state.applied ? [runRow("APPLIED")] : [] });
      if (path === "/api/migration/runs" && method === "POST")
        return route.fulfill({
          json: {
            id: RUN_ID,
            canApply: true,
            createdAt: NOW,
            createdBy: "Direktor",
            files: [{ name: "koch.xlsx", sha256: "ab".repeat(32), size: 12_345 }],
            missingProducts: 0,
            openingDate: "2026-12-01",
            source: "TEMPLATE",
            status: "CHECKED",
            sheets: [],
            opening: [
              {
                fileName: "koch.xlsx",
                canApply: true,
                cutoffDate: "2026-12-01",
                errors: [],
                errorsTruncated: false,
                warnings: [{ sheet: "Tovar", row: 4, message: "Seriya yaroqlilik muddati 3 oydan kam" }],
                groups: [],
                sections: [
                  { section: "GOODS", rows: 3, qty: 1240, amount: "18750000.00" },
                  { section: "CUSTOMER_DEBT", rows: 2, qty: 0, amount: "4200000.00" },
                ],
              },
            ],
          },
        });
      if (path === `/api/migration/runs/${RUN_ID}/apply` && method === "POST") {
        state.applied = true;
        state.applyMode = new URL(req.url()).searchParams.get("mode") ?? undefined;
        return route.fulfill({
          json: {
            runId: RUN_ID,
            status: "APPLIED",
            catalog: [],
            issues: [],
            issuesTruncated: false,
            documents: [
              {
                id: 501,
                number: "BQ-TSH-000101",
                section: "GOODS",
                branch: "Toshkent",
                branchId: 1,
                warehouse: "Asosiy ombor",
                rows: 3,
                posted: false,
              },
              { id: 502, number: "BQ-TSH-000102", section: "CUSTOMER_DEBT", branch: "Toshkent", branchId: 1, rows: 2, posted: false },
            ],
          },
        });
      }
      if (path === `/api/migration/runs/${RUN_ID}/reconcile`)
        return route.fulfill({
          json: {
            runId: RUN_ID,
            status: "APPLIED",
            match: true,
            rows: [
              {
                section: "GOODS",
                branch: "Toshkent",
                branchId: 1,
                warehouse: "Asosiy ombor",
                warehouseId: 1,
                sourceRows: 3,
                programRows: 3,
                sourceQty: 1240,
                programQty: 1240,
                sourceAmount: "18750000.00",
                programAmount: "18750000.00",
                document: "BQ-TSH-000101",
                documentStatus: "DRAFT",
                match: true,
              },
              {
                section: "CUSTOMER_DEBT",
                branch: "Toshkent",
                branchId: 1,
                sourceRows: 2,
                programRows: 2,
                sourceQty: 0,
                programQty: 0,
                sourceAmount: "4200000.00",
                programAmount: "4200000.00",
                document: "BQ-TSH-000102",
                documentStatus: "DRAFT",
                match: true,
              },
            ],
          },
        });
      return route.fulfill({ status: 404, json: { message: "mock yoʻq" } });
    },
  );
}

test("KOʻCH-6: koʻchish ustasi — shablon → tekshirish → qoralama → solishtirish", async ({ page }) => {
  await page.goto("/login");
  await field(page, "Login").fill(CEO_LOGIN);
  await field(page, "Parol").fill(CEO_PASSWORD);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);

  // Fayl — BQ1 shabloni (kalitsiz endpoint); varaqlarni haqiqiy server oʻqiydi
  const template = await page.request.get("/api/opening-import/template");
  expect(template.ok()).toBe(true);
  const bytes = await template.body();

  const state: { applied: boolean; applyMode?: string } = { applied: false };
  await enableNewFeatures(page);
  await mockMigration(page, state);
  await page.goto("/settings/migration");

  // 1-qadam: manba va sana; boʻsh tarix
  await expect(page.getByRole("heading", { name: "Koʻchish ustasi", level: 1 })).toBeVisible();
  await expect(page.getByText("Hali koʻchirish yoʻq")).toBeVisible();
  await page.getByText("100+ shabloni", { exact: true }).click();
  await page.getByRole("button", { name: "Davom etish" }).click();

  // 2-qadam: shablon havolasi, fayl, varaqlar
  await expect(page.getByRole("link", { name: /Shablonni yuklab olish/ })).toHaveAttribute("href", "/api/migration/template");
  await expect(page.getByText("Hali fayl yoʻq")).toBeVisible();
  await page.getByLabel("Fayl tanlash").setInputFiles({ name: "koch.xlsx", mimeType: XLSX, buffer: bytes });
  await expect(page.getByText("koch.xlsx").first()).toBeVisible();
  await page.getByRole("button", { name: "Tekshirish", exact: true }).click();

  // 3-qadam: natija — qoldiq va qarz tayyor, ogohlantirish jadvalda
  await expect(page.getByText("Qoldiq va qarz tayyor")).toBeVisible();
  await expect(page.getByText("Seriya yaroqlilik muddati 3 oydan kam")).toBeVisible();
  await expect(page.getByText("Tovar qoldigʻi").first()).toBeVisible();

  // 4-qadam: qoralama sifatida qoʻllash (tasdiq oynasi)
  await page.getByText("Qoralama sifatida", { exact: true }).click();
  await page.getByRole("button", { name: "Qoʻllash", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "Koʻchirishni qoʻllaysizmi?" });
  await expect(dialog).toContainText("qoralama boʻlib yoziladi");
  await dialog.getByRole("button", { name: "Qoʻllash", exact: true }).click();
  await expect(page.getByText("Koʻchirish qoʻllandi — qoralamalar yaratildi").first()).toBeVisible();
  expect(state.applyMode).toBe("DRAFT");
  await expect(page.getByRole("cell", { name: "BQ-TSH-000101" })).toBeVisible();
  await expect(page.getByRole("cell", { name: "BQ-TSH-000102" })).toBeVisible();

  // 5-qadam: solishtirish — fayl va dastur jami bir xil
  await page.getByRole("button", { name: "Solishtirish", exact: true }).click();
  await expect(page.getByText("Hammasi toʻgʻri koʻchdi")).toBeVisible();
  await expect(page.getByRole("cell", { name: "1 240 / 1 240" })).toBeVisible();
});

test("KOʻCH-6: kalit oʻchiq — usta yopiq holati", async ({ page }) => {
  await page.goto("/login");
  await field(page, "Login").fill(CEO_LOGIN);
  await field(page, "Parol").fill(CEO_PASSWORD);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
  // e2e bazasida «Yangi imkoniyatlar» standart oʻchiq — kalitni majburan olib tashlaymiz
  await page.route(
    (url) => url.pathname === "/api/shell" || url.pathname === "/api/auth/me",
    async (route) => {
      const res = await route.fetch();
      if (!res.ok()) return route.fulfill({ response: res });
      const body = await res.json();
      const me = route.request().url().includes("/api/shell") ? body.me : body;
      if (me) me.features = (me.features ?? []).filter((f: string) => f !== "new_features");
      await route.fulfill({ response: res, json: body });
    },
  );
  await page.goto("/settings/migration");
  await expect(page.getByText("Koʻchish ustasi yoqilmagan")).toBeVisible();
  await expect(page.getByRole("link", { name: "Sozlamalarga oʻtish" })).toBeVisible();
});
