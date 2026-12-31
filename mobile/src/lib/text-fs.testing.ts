// Testlar uchun: matn saqlaydigan xotira fayl tizimi (ilovaga kirmaydi).
import type { RawFs } from "./local-io.ts";

/** Matn saqlaydigan xotira fayl tizimi; {@code crash} — shu amalda ilova yopiladi (yozish yarmida / koʻchirish oraligʻida). */
export function textFs(files: Record<string, string> = {}) {
  const fs: RawFs & { files: Record<string, string>; crash?: (op: "write" | "move", name: string) => boolean; failRead?: boolean } = {
    files,
    async readText(name) {
      if (fs.failRead) throw new Error("oʻqib boʻlmadi");
      return name in files ? files[name] : null;
    },
    async writeText(name, text) {
      if (fs.crash?.("write", name)) {
        files[name] = text.slice(0, Math.floor(text.length / 2)); // yarim yozildi
        throw new Error("ilova yopildi");
      }
      files[name] = text;
    },
    async moveOver(from, to) {
      delete files[to]; // iOS: eskisini oʻchirish → koʻchirish
      if (fs.crash?.("move", to)) throw new Error("ilova yopildi");
      files[to] = files[from];
      delete files[from];
    },
  };
  return fs;
}
