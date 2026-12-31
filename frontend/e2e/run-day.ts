/**
 * E2E ishga tushgan kun (Asia/Tashkent, `YYYY-MM-DD`). `playwright.config.ts` uni `E2E_RUN_DAY` ga bir marta yozadi — worker’lar
 * meros oladi, shuning uchun barcha fayllar uchun bitta qiymat. Solishtirishda davr `from=RUN_DAY&to=today()`: tungi CI 23:30 da
 * boshlanib 00:00 dan oshsa ham hujjatlar davrdan tushib qolmaydi.
 */
export function tashkentDay(at: Date = new Date()): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(at);
}

export const RUN_DAY: string = process.env.E2E_RUN_DAY ?? tashkentDay();
