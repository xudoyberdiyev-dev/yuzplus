// Mahalliy JSON fayllar (sof qism, testlanadi): atomik yozish va «yoʻq / buzilgan / qiymat» holatlarini ajratib oʻqish.
// Fayl tizimi tashqaridan beriladi (ilovada expo-file-system, testda xotira).
import type { LocalIo, ReadResult } from "./owned-list.ts";
import { TMP_SUFFIX } from "./owner-core.ts";

/** Xom fayl tizimi: matn oʻqish (yoʻq — null), yozish va ustidan koʻchirish. */
export type RawFs = {
  readText(name: string): Promise<string | null>;
  writeText(name: string, text: string): Promise<void>;
  /** {@code from} → {@code to} (bor boʻlsa ustidan). Ichida «eskisini oʻchirish → koʻchirish» boʻlishi mumkin. */
  moveOver(from: string, to: string): Promise<void>;
};

async function readOne<T>(fs: RawFs, name: string): Promise<ReadResult<T>> {
  let text: string | null;
  try {
    text = await fs.readText(name);
  } catch {
    return { state: "corrupt" }; // oʻqib boʻlmadi — «yoʻq» deb hisoblanmaydi (ustidan yozilmasin)
  }
  if (text === null) return { state: "missing" };
  try {
    return { state: "ok", value: JSON.parse(text) as T };
  } catch {
    return { state: "corrupt" };
  }
}

/**
 * Atomik yozish: yangi holat toʻliq {@code name + TMP_SUFFIX} ga yoziladi, keyin asosiy fayl oʻrniga koʻchiriladi —
 * yozish yarmida ilova yopilsa asosiy fayl eski holatda butun qoladi (yarim yozilgan navbat «[]» boʻlib yoʻqolmaydi).
 * Koʻchirish «eskisini oʻchirish → koʻchirish» boʻlsa va oraliqda uzilsa — asosiy fayl yoʻq, yangi holat oraliq faylda:
 * oʻqishda shundan olinadi.
 */
export function atomicIo(fs: RawFs): LocalIo {
  async function inspect<T>(name: string): Promise<ReadResult<T>> {
    const main = await readOne<T>(fs, name);
    if (main.state === "ok") return main;
    const tmp = await readOne<T>(fs, name + TMP_SUFFIX);
    return tmp.state === "ok" ? tmp : main;
  }
  return {
    inspect,
    async read<T>(name: string, fallback: T): Promise<T> {
      const r = await inspect<T>(name);
      return r.state === "ok" ? r.value : fallback;
    },
    async write(name: string, value: unknown): Promise<void> {
      const tmp = name + TMP_SUFFIX;
      await fs.writeText(tmp, JSON.stringify(value));
      await fs.moveOver(tmp, name);
    },
  };
}
