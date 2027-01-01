import { defineConfig, devices } from "@playwright/test";
import { tashkentDay } from "./e2e/run-day";

// Butun e2e uchun bitta «ishga tushgan kun» (e2e/run-day.ts) — worker’lar env’ni meros oladi
process.env.E2E_RUN_DAY ??= tashkentDay();

/**
 * E2E (1.8): haqiqiy backend (PostgreSQL bilan) + `next start`. CI'da `e2e` ishi ishga tushiradi;
 * mahalliy: backend :8080 da, `BACKEND_URL=http://localhost:8080 pnpm build && pnpm start`, keyin `pnpm e2e`.
 */
/**
 * CI e2e ikki parallel guruhga boʻlingan (26.12: bitta job 25 daqiqa chegarasiga yaqinlashdi). Har guruh oʻz toza bazasida
 * `first-run` va `roles-chain` dan boshlaydi (kompaniya, CEO paroli, rol xodimlari), keyin:
 *  - `zanjir` — sinovchi ssenariylari (`ssenariy-*`, bir-biriga bogʻliq, alifbo tartibida) va `zv-role-sweep` (vaqt muvozanati uchun);
 *  - `boshqa` — qolgan hamma fayllar (ssenariylar maʼlumotiga bogʻliq emas), 15-ssenariy («3-yanvar kuni»), 16-ssenariy (BQ qayta tahrir), 18-ssenariy (yil chegarasi) 19-ssenariy (ikki xodim bir vaqtda) va 20-ssenariy (uzilgan soʻrov), 21-ssenariy (xatoni tuzatish), 23-ssenariy (iflos Excel) (hammasiga faqat `first-run`
 *    kerak, filiali alohida; vaqt zaxirasi eng katta guruh — «zanjir» va «pul» uzaymaydi);
 *  - `pul` — 8-ssenariy («Pul nazorati»): fon tekshiruvini (har 15 daqiqada) kutadi — «zanjir» 25 daqiqadan oshmasligi uchun alohida
 *    (oʻz xodimlari va maʼlumotini yaratadi, faqat `first-run` kerak); 22-ssenariy (uzilgan soʻrov, 2-qism) ham shu yerda — «boshqa»
 *    guruhida xodimlar chegarasi (40) tugagan; 24-ssenariy (rollar chegarasi, 9 xodim) ham shu sababdan shu yerda.
 * `E2E_GROUP` berilmasa (mahalliy) — hamma fayl, avvalgidek.
 */
const BASE_FILES = /\/(first-run|roles-chain)\.spec\.ts$/;
const CHAIN_FILES = /\/(ssenariy-(?!15-|16-|18-|19-|20-|21-|22-|23-|24-)[^/]*|zv-role-sweep)\.spec\.ts$/;
const MONEY_FILES = /\/ssenariy-(8-pul-nazorati|22-uzilgan-sorov-2|24-rollar-chegarasi)\.spec\.ts$/;
const FIRST_RUN = /\/first-run\.spec\.ts$/;
const group = process.env.E2E_GROUP;
if (group !== undefined && group !== "" && group !== "zanjir" && group !== "boshqa" && group !== "pul") {
  throw new Error(`E2E_GROUP notoʻgʻri: «${group}». Ruxsat etilgan: zanjir, boshqa, pul (yoki boʻsh — hamma fayl).`);
}
const groupMatch: RegExp[] | undefined =
  group === "zanjir" ? [BASE_FILES, CHAIN_FILES] : group === "pul" ? [FIRST_RUN, MONEY_FILES] : undefined;
const groupIgnore: RegExp[] | undefined = group === "boshqa" ? [CHAIN_FILES, MONEY_FILES] : group === "zanjir" ? [MONEY_FILES] : undefined;

export default defineConfig({
  testDir: "./e2e",
  ...(groupMatch ? { testMatch: groupMatch } : {}),
  ...(groupIgnore ? { testIgnore: groupIgnore } : {}),
  fullyParallel: false,
  workers: 1,
  retries: 0,
  // P2: koʻp rolli zanjir testlari (3–5 kirish + hujjatlar) CI runnerʼda 60 s ga yaqinlashadi — 18.11 dagi «beqaror» yiqilishlar
  // (roles-chain «reysga chiqadi», o16 «3 dona → yigʻish») aynan test byudjeti tugashi edi (1.0m), mantiq xatosi emas.
  timeout: 120_000,
  expect: { timeout: 10_000 },
  reporter: process.env.CI ? [["list"], ["html", { open: "never" }]] : "list",
  use: {
    baseURL: process.env.E2E_BASE_URL ?? "http://localhost:3000",
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
    locale: "uz-UZ",
    timezoneId: "Asia/Tashkent",
  },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"], viewport: { width: 1440, height: 900 } } }],
});
