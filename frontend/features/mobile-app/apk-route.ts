import { connection } from "next/server";
import { resolveApkUrl, type ApkChannel } from "./apk-source";

/**
 * Yangi APK chiqqanda eski yoʻnaltirish brauzer, proksi yoki CDN keshidan berilib qolmasin: javob hech qayerda saqlanmaydi
 * (`Cache-Control` — brauzer va oraliq proksilar, `CDN-Cache-Control` — CDN, `Pragma`/`Expires` — eski HTTP/1.0 keshlar).
 */
export const NO_CACHE_HEADERS: Readonly<Record<string, string>> = {
  "Cache-Control": "no-store, no-cache, must-revalidate, max-age=0",
  "CDN-Cache-Control": "no-store",
  Pragma: "no-cache",
  Expires: "0",
};

/** XH-7: `/app/apk` va `/app/apk/sinov` uchun umumiy ishlovchi — har soʻrovda yangi manzil (imzolangan havola qisqa muddatli). */
export async function apkRedirect(channel: ApkChannel): Promise<Response> {
  await connection();
  const url = await resolveApkUrl(channel, process.env);
  if (!url) {
    return new Response(
      "Ilova fayli hozir topilmadi — birozdan soʻng qayta urinib koʻring yoki administratorga murojaat qiling.\n" +
        "Файл приложения сейчас недоступен — попробуйте позже или обратитесь к администратору.\n",
      { status: 503, headers: { "Content-Type": "text/plain; charset=utf-8", ...NO_CACHE_HEADERS } },
    );
  }
  return new Response(null, { status: 302, headers: { Location: url, ...NO_CACHE_HEADERS } });
}
