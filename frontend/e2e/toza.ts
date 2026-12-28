import { createHmac } from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

/**
 * 17-ssenariy («Toza kompaniya») qismlari orasidagi holat: 17 (1–2-qism) super admin 2FA kalitini va yangi kompaniya Direktori
 * loginini shu faylga yozadi, 17c (3-qism) oʻqiydi. Playwright fayllar orasida xotirani boʻlishmaydi (yiqilgan testdan keyin
 * worker qayta ishga tushadi) — shuning uchun vaqtinchalik fayl (CI runner bilan birga yoʻqoladi, repoga tushmaydi).
 */
export type TozaState = {
  platformSecret?: string;
  director?: string;
  platformPassword?: string;
  /** 17c: «Parolni almashtirish» ikki marta bosilganda foydalanuvchi koʻrgan natija. */
  platformDoubleClick?: { toast: boolean; dialogOpen: boolean; alert: string[] };
  /** Oxirgi ishlatilgan 2FA oraliq raqami (worker qayta ishga tushsa ham, 17 va 17c ikkalasida). */
  totpStep?: number;
};

const FILE = join(tmpdir(), `yuzplus-e2e-toza-${process.env.E2E_RUN_DAY ?? "kun"}.json`);

export function loadToza(): TozaState {
  return existsSync(FILE) ? (JSON.parse(readFileSync(FILE, "utf8")) as TozaState) : {};
}

export function saveToza(patch: TozaState): void {
  writeFileSync(FILE, JSON.stringify({ ...loadToza(), ...patch }), { mode: 0o600 });
}

/** RFC 6238 (SHA-1, 30 s, 6 xona) — telefon ilovasi oʻrniga; `step` — 30 soniyalik oraliq raqami. */
export function totpAt(secret: string, step: number): string {
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = "";
  for (const ch of secret.replace(/[\s=]/g, "").toUpperCase()) bits += alphabet.indexOf(ch).toString(2).padStart(5, "0");
  const key = Buffer.from((bits.match(/.{8}/g) ?? []).map((b) => parseInt(b, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(step));
  const h = createHmac("sha1", key).update(counter).digest();
  const o = h[h.length - 1] & 0xf;
  return String((h.readUInt32BE(o) & 0x7fffffff) % 1_000_000).padStart(6, "0");
}

/**
 * Server har kodni bir marta qabul qiladi (takror — rad). Oxirgi ishlatilgan oraliqdan (holat faylida) keyingisi kelguncha kutadi
 * va oraliq oxiriga 3 soniyadan kam qolgan boʻlsa — keyingisini (30 s chegarasi beqarorligi).
 */
export async function freshTotp(secret: string): Promise<string> {
  for (;;) {
    const now = Date.now() / 1000;
    const step = Math.floor(now / 30);
    if (step > (loadToza().totpStep ?? 0) && 30 - (now % 30) > 3) {
      saveToza({ totpStep: step });
      return totpAt(secret, step);
    }
    await new Promise((r) => setTimeout(r, 1000));
  }
}
