import { connection } from "next/server";
import { resolveApkUrl, type ApkChannel } from "./apk-source";

/** XH-7: `/app/apk` va `/app/apk/sinov` uchun umumiy ishlovchi — har soʻrovda yangi manzil (imzolangan havola qisqa muddatli). */
export async function apkRedirect(channel: ApkChannel): Promise<Response> {
  await connection();
  const url = await resolveApkUrl(channel, process.env);
  if (!url) {
    return new Response(
      "Ilova fayli hozir topilmadi — birozdan soʻng qayta urinib koʻring yoki administratorga murojaat qiling.\n" +
        "Файл приложения сейчас недоступен — попробуйте позже или обратитесь к администратору.\n",
      { status: 503, headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store" } },
    );
  }
  return new Response(null, { status: 302, headers: { Location: url, "Cache-Control": "no-store" } });
}
