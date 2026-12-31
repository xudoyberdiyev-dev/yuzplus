/**
 * XH-7: APK havolalari oʻz serverimizga (`/app/apk`) qaraydi — repo yopilsa ham ishlaydi.
 * Server yoʻli faylni qayerdan berishni `apk-source.ts` da hal qiladi (GitHub Releases token bilan yoki boshqa manzil).
 * QR uchun toʻliq manzil kerak: `NEXT_PUBLIC_SITE_URL` (standart — production domeni).
 */
export const APK_PATH = "/app/apk";
export const APK_DEV_PATH = "/app/apk/sinov";

const SITE_URL = (process.env.NEXT_PUBLIC_SITE_URL ?? "https://app.100plus.uz").replace(/\/+$/, "");

/** Barqaror reliz (main) — server va klientda ishlatiladi. */
export const APK_URL = `${SITE_URL}${APK_PATH}`;
/** Sinov (develop) relizi. */
export const APK_DEV_URL = `${SITE_URL}${APK_DEV_PATH}`;
