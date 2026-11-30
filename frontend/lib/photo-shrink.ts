/**
 * EQ3: telefon kamerasi rasmi (ko'pincha 4–10 MB) yuborishdan oldin kichraytiriladi.
 * Aks holda server (≤ 5 MB) yoki proksi (Vercel) rad etadi, rasm saqlanmaydi va haydovchi
 * «Yetkazildi» bosganda «Kamida 1 ta rasm kerak» degan xatoni ko'radi.
 */
export const PHOTO_MAX_SIDE = 1600;
export const PHOTO_MAX_BYTES = 5 * 1024 * 1024;

/** Uzun tomoni `max` dan oshmaydigan o'lcham (nisbat saqlanadi, kattalashtirilmaydi). */
export function fitWithin(width: number, height: number, max = PHOTO_MAX_SIDE): { width: number; height: number } {
  const long = Math.max(width, height);
  if (long <= max || long <= 0) return { width, height };
  const k = max / long;
  return { width: Math.max(1, Math.round(width * k)), height: Math.max(1, Math.round(height * k)) };
}

/** Kichraytirish kerakmi: katta hajm, katta o'lcham yoki server qabul qilmaydigan tur (masalan, HEIC). */
export function needsShrink(type: string, size: number, width: number, height: number): boolean {
  const ok = type === "image/jpeg" || type === "image/png" || type === "image/webp";
  return !ok || size > PHOTO_MAX_BYTES * 0.8 || Math.max(width, height) > PHOTO_MAX_SIDE;
}

/** Brauzerda JPEG ga qayta kodlaydi; imkoni bo'lmasa — asl fayl (server o'zi tekshiradi). */
export async function shrinkPhoto(file: Blob): Promise<Blob> {
  if (typeof createImageBitmap !== "function" || typeof document === "undefined") return file;
  try {
    const bmp = await createImageBitmap(file);
    if (!needsShrink(file.type, file.size, bmp.width, bmp.height)) {
      bmp.close();
      return file;
    }
    const { width, height } = fitWithin(bmp.width, bmp.height);
    const canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext("2d");
    if (!ctx) return file;
    ctx.drawImage(bmp, 0, 0, width, height);
    bmp.close();
    const out = await new Promise<Blob | null>((res) => canvas.toBlob(res, "image/jpeg", 0.8));
    return out && out.size > 0 ? out : file;
  } catch {
    return file;
  }
}
