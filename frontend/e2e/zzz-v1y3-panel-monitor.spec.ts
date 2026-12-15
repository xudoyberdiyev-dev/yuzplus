import { expect, test, type Page } from "@playwright/test";

/**
 * V1Y-3 (K3, egasi 15.12.2026): rahbar uchun Markirovka / Yigʻish / Haydovchi panellari kuzatuvi — faqat koʻrish.
 * Filial rahbari menyuda «Panellar kuzatuvi»ni koʻradi, uch yorliq ochiladi, amal tugmalari yoʻq; panel sahifasida «Ruxsat yoʻq»
 * oʻrniga kuzatuv. Markirovkachi va Operatorda — yoʻq. Server mantigʻi (filial doirasi, 403) — OrderIT.panelMonitorForManagersOnly.
 * Foydalanuvchilar `first-run` va `roles-chain` da yaratilgan.
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";

function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page, login: string, password = PASSWORD) {
  await page.context().clearCookies();
  await page.goto("/login");
  await field(page, "Login").fill(login);
  await field(page, "Parol").fill(password);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

const ACTIONS = /^(Boshlash|Keyingisini olish|Yakunlash|Yigʻishni boshlash|Markirovkani boshlash|Reysni boshlash)/;

test("Filial rahbari: panellar kuzatuvi — uch yorliq, faqat koʻrish", async ({ page }) => {
  await login(page, "manager.1");
  const nav = page.getByRole("navigation", { name: "Asosiy menyu" });
  await nav.getByRole("link", { name: "Panellar kuzatuvi" }).click();
  await expect(page).toHaveURL(/\/panel-monitor/);
  await expect(page.getByRole("heading", { name: "Panellar kuzatuvi", level: 1 })).toBeVisible();

  await expect(page.getByTestId("panel-monitor-marking")).toBeVisible();
  await expect(page.getByText("Ishlayotgan xodimlar", { exact: true })).toBeVisible();
  await expect(page.getByText("Navbatda — eng uzoq kutayotgani tepada", { exact: true }).first()).toBeVisible();

  await page.getByRole("tab", { name: "Yigʻish" }).click();
  await expect(page).toHaveURL(/tab=picking/);
  await expect(page.getByTestId("panel-monitor-picking")).toBeVisible();

  await page.getByRole("tab", { name: "Haydovchilar" }).click();
  await expect(page).toHaveURL(/tab=delivery/);
  await expect(page.getByTestId("panel-monitor-delivery")).toBeVisible();
  await expect(page.getByText("Faol reyslar — eng uzoq davom etayotgani tepada", { exact: true }).first()).toBeVisible();
  await expect(page.getByRole("button", { name: ACTIONS })).toHaveCount(0);

  // Panel sahifasi: «Ruxsat yoʻq» oʻrniga kuzatuv
  await page.goto("/marking");
  await expect(page.getByRole("heading", { name: "Markirovka paneli", level: 1 })).toBeVisible();
  await expect(page.getByText("Faqat koʻrish", { exact: true })).toBeVisible();
  await expect(page.getByText("Ruxsat yoʻq", { exact: true })).toHaveCount(0);
  await expect(page.getByRole("button", { name: ACTIONS })).toHaveCount(0);
  await page.goto("/picking");
  await expect(page.getByRole("heading", { name: "Yigʻish paneli", level: 1 })).toBeVisible();
  await page.goto("/driver");
  await expect(page.getByRole("heading", { name: "Haydovchilar paneli", level: 1 })).toBeVisible();
});

test("Markirovkachi: kuzatuv menyusi yoʻq, sahifa — ruxsat yoʻq", async ({ page }) => {
  await login(page, "marker.1");
  const nav = page.getByRole("navigation", { name: "Asosiy menyu" });
  await expect(nav.getByRole("link").first()).toBeVisible();
  await expect(nav.getByRole("link", { name: "Panellar kuzatuvi" })).toHaveCount(0);
  await page.goto("/panel-monitor");
  await expect(page.getByText(/^Panellar kuzatuvi rahbarlar uchun/)).toBeVisible();
});
