// Xodimga bogʻlangan mahalliy navbat (sof qism, testlanadi): fayl oʻqish/yozish tashqaridan beriladi.
// Joriy xodimniki koʻrinadi va yuboriladi; boshqa xodimniki xotirada yashiriladi, lekin faylda saqlanadi
// (oʻchirilmaydi — faqat aniq chiqishda tasdiq bilan yoki egasi qayta kirganda yuborilib tozalanadi).
import { FORMAT_MARKER, ORPHANS_FILE, migrateLegacy, splitByOwner, topLevelOwner, type OwnerAccess } from "./owner-core.ts";

export type LocalIo = {
  read<T>(name: string, fallback: T): Promise<T>;
  write(name: string, value: unknown): Promise<void>;
};

/** Sessiya yoʻq (muddati tugagan) — navbatga qoʻyib boʻlmaydi: «Sessiya tugadi — qayta kiring». */
export class SessionGoneError extends Error {
  constructor() {
    super("session.gone");
    this.name = "SessionGoneError";
  }
}

type Loaded<T> = { mine: T[]; foreign: T[]; owner: number };

export class OwnedList<T> {
  private mine: T[] | null = null;
  private foreign: T[] = [];
  private owner: number | null = null;
  private loading: Promise<Loaded<T> | null> | null = null;
  private gen = 0;
  private readonly io: LocalIo;
  readonly file: string;
  private readonly me: () => Promise<number | null>;
  private readonly access: OwnerAccess<T>;

  constructor(io: LocalIo, file: string, me: () => Promise<number | null>, access: OwnerAccess<T> = topLevelOwner as unknown as OwnerAccess<T>) {
    this.io = io;
    this.file = file;
    this.me = me;
    this.access = access;
  }

  /** Har qayta oʻqish/tozalashda oshadi: uzoq amal (yuborish) oʻzgarganini bilib, eski holatni yozmaydi. */
  get generation(): number {
    return this.gen;
  }

  /** Navbat kim uchun yuklangan (yuklanmagan — null). */
  get loadedFor(): number | null {
    return this.owner;
  }

  /** Joriy xodimning yuklangan yozuvlari (yuklanmagan — boʻsh). */
  current(): readonly T[] {
    return this.mine ?? [];
  }

  /** Xotiradagi holat tashlanadi — keyingi {@link load} faylni joriy xodim boʻyicha qayta saralaydi. */
  reset(): void {
    this.mine = null;
    this.foreign = [];
    this.owner = null;
    this.loading = null;
    this.gen++;
  }

  /** Joriy xodimning yozuvlari (jonli roʻyxat). Sessiya yoʻq — boʻsh (fayl saqlanadi). */
  async load(): Promise<T[]> {
    for (;;) {
      if (this.mine !== null) return this.mine;
      const gen = this.gen;
      const p = (this.loading ??= this.read());
      const r = await p;
      if (gen !== this.gen) continue; // oʻqish paytida tozalandi/qayta oʻqildi
      if (this.loading === p) this.loading = null;
      if (r === null) return [];
      if (this.mine === null) {
        this.mine = r.mine;
        this.foreign = r.foreign;
        this.owner = r.owner;
      }
      return this.mine;
    }
  }

  private async read(): Promise<Loaded<T> | null> {
    const me = await this.me();
    const items = await this.migrate(await this.io.read<T[]>(this.file, []), me);
    if (me === null) return null;
    const { mine, foreign } = splitByOwner(items, me, this.access);
    return { mine, foreign, owner: me };
  }

  /** Bir martalik: eski formatdagi (egasiz) yozuvlar xodimga bogʻlanadi yoki alohida saqlanadi. */
  private async migrate(raw: T[], me: number | null): Promise<T[]> {
    const marker = await this.io.read<Record<string, number>>(FORMAT_MARKER, {});
    if (marker[this.file]) return raw;
    const { items, orphans } = migrateLegacy(raw, me, this.access);
    if (orphans.length > 0) {
      const all = await this.io.read<Record<string, unknown[]>>(ORPHANS_FILE, {});
      await this.io.write(ORPHANS_FILE, { ...all, [this.file]: orphans });
    }
    if (raw.length > 0) await this.io.write(this.file, items);
    await this.io.write(FORMAT_MARKER, { ...(await this.io.read<Record<string, number>>(FORMAT_MARKER, {})), [this.file]: 1 });
    return items;
  }

  /** Faylga: joriy xodimniki + boshqalarniki (begona yozuv hech qachon jimgina oʻchmaydi). Yuklanmagan — yozilmaydi. */
  async save(): Promise<void> {
    if (this.mine === null) return;
    await this.io.write(this.file, [...this.mine, ...this.foreign]);
  }

  /** Joriy xodim nomidan qoʻshish. Sessiya yoʻq yoki almashgan — {@link SessionGoneError}. */
  async add(item: T): Promise<T> {
    const list = await this.load();
    const me = await this.me();
    if (this.mine !== list || me === null || me !== this.owner) throw new SessionGoneError();
    const owned = this.access.assign(item, me);
    list.push(owned);
    await this.save();
    return owned;
  }

  /** Joriy xodimning yozuvlarini almashtirish (yuklanmagan — hech narsa). */
  replace(fn: (items: T[]) => T[]): void {
    if (this.mine !== null) this.mine = fn(this.mine);
  }

  /** Telefondagi jami (joriy + boshqa xodimlarniki), sessiyasiz ham. */
  async countAll(): Promise<number> {
    if (this.mine !== null) return this.mine.length + this.foreign.length;
    return (await this.io.read<T[]>(this.file, [])).length;
  }

  /** Aniq chiqishda: hammasi (boshqa xodimlarniki ham) oʻchiriladi. */
  async wipe(): Promise<void> {
    this.reset();
    await this.io.write(this.file, []);
  }
}

/** Sessiyasiz koʻchirishda egasi aniqlanmagan yozuvlar soni. */
export async function orphanCount(io: LocalIo): Promise<number> {
  const all = await io.read<Record<string, unknown[]>>(ORPHANS_FILE, {});
  return Object.values(all).reduce((n, list) => n + (Array.isArray(list) ? list.length : 0), 0);
}

/**
 * Navbatni boshidan tartib bilan yuboradi. {@code step}: "done" — yozuv navbatdan chiqadi, "stop" — toʻxtash (yozuv qoladi).
 * Faqat yuklangan xodim sessiyasida yuboriladi; sessiya almashgan, tugagan yoki navbat qayta oʻqilgan/tozalangan boʻlsa —
 * hech narsa yozmasdan chiqadi (eski holat ustidan yozilmaydi).
 */
export async function drain<T>(
  list: OwnedList<T>,
  me: () => Promise<number | null>,
  key: (item: T) => string,
  step: (item: T, alive: () => boolean) => Promise<"done" | "stop">,
): Promise<void> {
  for (;;) {
    const items = await list.load();
    const gen = list.generation;
    const next = items[0];
    if (next === undefined) return;
    const who = await me();
    if (list.generation !== gen) return;
    if (who === null) return; // sessiya tugagan — egasi qayta kirguncha kutadi
    if (who !== list.loadedFor) {
      list.reset(); // boshqa xodim kirgan — keyingi yuklash qayta saralaydi
      return;
    }
    const r = await step(next, () => list.generation === gen);
    if (list.generation !== gen || r === "stop") return;
    const k = key(next);
    list.replace((xs) => xs.filter((x) => key(x) !== k));
    await list.save();
  }
}
