import { defineConfig, devices } from "@playwright/test";

/** Tungi audit (faqat audit branch'i): asosiy e2e toʻplamidan KEYIN alohida ishga tushadi. */
export default defineConfig({
  testDir: ".",
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 150 * 60_000,
  reporter: [["list"]],
  use: {
    baseURL: process.env.E2E_BASE_URL ?? "http://localhost:3000",
    locale: "uz-UZ",
    timezoneId: "Asia/Tashkent",
    trace: "off",
    screenshot: "off",
  },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"], viewport: { width: 1440, height: 900 } } }],
});
