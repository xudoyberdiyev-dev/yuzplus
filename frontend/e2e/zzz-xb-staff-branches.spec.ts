import { expect, test, type Page } from "@playwright/test";

/**
 * XB (egasi 01.12.2026): Xodimlar va filial ruxsatlari — kamida 2 rol nomidan (Direktor + asosiy rol).
 * Foydalanuvchilar `first-run` va `roles-chain` da yaratilgan: ceo (Direktor), keeper.1 (Ombor mudiri), manager.1 (Filial rahbari).
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";
const CEO = { login: process.env.E2E_CEO_LOGIN ?? "ceo", password: "Yangi-CEO-parol-2026" };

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

test("XB6: Ombor mudiri menyusida «Filiallar» yoʻq va filial yarata olmaydi", async ({ page }) => {
  await login(page, { login: "keeper.1", password: PASSWORD });
  const nav = page.getByRole("navigation", { name: "Asosiy menyu" });
  await expect(nav.getByRole("link").first()).toBeVisible();
  const hrefs = await nav.locator("a[href]").evaluateAll((els) => els.map((e) => e.getAttribute("href") ?? ""));
  expect(hrefs).not.toContain("/settings/branches");

  await page.request.get("/api/auth/csrf");
  const csrf = decodeURIComponent((await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
  const res = await page.request.post("/api/branches", {
    headers: { "X-XSRF-TOKEN": csrf },
    data: { code: "XBW", name: "X", legalName: "X", tin: "309876543" },
  });
  expect(res.status()).toBe(403);
  expect(((await res.json()) as { code?: string }).code).not.toBe("auth.csrf");

  await page.goto("/settings/branches");
  await expect(page.getByRole("button", { name: "Yangi filial" })).toHaveCount(0);
});

test("XB6: Direktor «Filiallar» da «Yangi filial» tugmasini koʻradi", async ({ page }) => {
  await login(page, CEO);
  await page.goto("/settings/branches");
  await expect(page.getByRole("heading", { level: 1, name: /Filiallar/ })).toBeVisible();
  await expect(page.getByRole("button", { name: "Yangi filial" })).toBeVisible();
});
