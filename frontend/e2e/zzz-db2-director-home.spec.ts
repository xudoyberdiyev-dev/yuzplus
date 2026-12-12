import { expect, test, type Page } from "@playwright/test";

/**
 * DB2 (egasi 12.12.2026): direktor bosh sahifasi — eng tepada «Tasdigʻingizni kutmoqda», «Kassada hozir» kartasi, filiallar bitta
 * jadvalda, yopiq boʻlimlar (holati eslab qolinadi). Tasdiq soni brauzerda toʻldiriladi (haqiqiy javob + page.route) — e2e bazasida
 * tasdiq kutayotgan hujjat boʻlmasligi mumkin; server hisobi — DirectorHomeIT. Filial rahbari bosh sahifasi oʻzgarmaydi.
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

test("DB2-1: Direktor — tasdiqlar eng tepada, «Koʻrish» tegishli roʻyxatga olib boradi", async ({ page }) => {
  await page.route("**/api/home/director**", async (route) => {
    const res = await route.fetch();
    const body = await res.json();
    body.approvals = (body.approvals as Array<{ kind: string; count: number; amount?: string }>).map((a) =>
      a.kind === "CASH_OUT" ? { ...a, count: 3, amount: "7450000.00" } : a,
    );
    await route.fulfill({ response: res, json: body });
  });
  await login(page, "director.1");
  const block = page.getByTestId("director-approvals");
  await expect(block).toBeVisible();
  await expect(block.getByRole("heading", { name: /Tasdigʻingizni kutmoqda/ })).toBeVisible();
  const row = block.getByRole("link", { name: /Kassa \/ bank chiqimi/ });
  await expect(row).toContainText("3 ta");
  await expect(row).toContainText("7 450 000,00");
  // «Kassada hozir» kartasi va birlashgan filiallar jadvali
  await expect(page.getByRole("link", { name: /Kassada hozir/ })).toBeVisible();
  await expect(page.getByTestId("director-branches")).toBeVisible();
  await expect(page.getByTestId("director-branches").getByRole("columnheader", { name: "Tasdiq kutmoqda" })).toBeVisible();
  await row.click();
  await expect(page).toHaveURL(/\/cash\?tab=ops/);
});

test("DB2-5: yopiq boʻlim ochiladi va holati eslab qolinadi", async ({ page }) => {
  await login(page, "director.1");
  const fold = page.getByTestId("fold-orders");
  const btn = fold.getByRole("button", { name: /Buyurtma holatlari/ });
  await expect(btn).toHaveAttribute("aria-expanded", "false");
  await btn.click();
  await expect(btn).toHaveAttribute("aria-expanded", "true");
  await expect(fold.getByRole("tablist")).toBeVisible();
  await page.reload();
  await expect(page.getByTestId("fold-orders").getByRole("button", { name: /Buyurtma holatlari/ })).toHaveAttribute(
    "aria-expanded",
    "true",
  );
  // keyingi testlar uchun yopib qoʻyamiz
  await page
    .getByTestId("fold-orders")
    .getByRole("button", { name: /Buyurtma holatlari/ })
    .click();
});

test("DB2: Filial rahbari bosh sahifasi oʻzgarmaydi (direktor tasdiq bloki yoʻq)", async ({ page }) => {
  await login(page, "manager.1");
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  await expect(page.getByTestId("director-approvals")).toHaveCount(0);
  await expect(page.getByTestId("fold-orders")).toHaveCount(0);
});
