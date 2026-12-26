// Xodimga bogʻlangan mahalliy navbat (sof qism, testlanadi): fayl oʻqish/yozish tashqaridan beriladi.
// Joriy xodimniki koʻrinadi va yuboriladi; boshqa xodimniki xotirada yashiriladi, lekin faylda saqlanadi
// (oʻchirilmaydi — faqat aniq chiqishda tasdiq bilan yoki egasi qayta kirganda yuborilib tozalanadi).
import { FORMAT_MARKER, ORPHANS_FILE, ORPHANS_TEMP, migrateLegacy, splitByOwner, topLevelOwner, type OwnerAccess } from "./owner-core.ts";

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

// Umumiy fayllar (koʻchirish belgisi, egasizlar) bir nechta navbat tomonidan yoziladi: oʻqish-oʻzgartirish-yozish
// bitta-bitta (promise zanjiri) — sessiyasiz bir vaqtda ikki navbat koʻchirilsa ham biri ikkinchisini ustidan yozmaydi.
const chains = new WeakMap<LocalIo, Promise<unknown>>();

/** {@code io} boʻyicha ketma-ket bajarish (oldingi xato boʻlsa ham navbat davom etadi). */
export function serial<R>(io: LocalIo, fn: () => Promise<R>): Promise<R> {
  const prev = chains.get(io) ?? Promise.resolve();
  const run = prev.then(fn, fn);
  chains.set(
    io,
    run.catch(() => undefined),
  );
  return run;
}

type Orphans = Record<string, unknown[]>;
const MISSING: unique symbol = Symbol("missing");

function isOrphans(v: unknown): v is Orphans {
  return typeof v === "object" && v !== null && !Array.isArray(v);
}

/**
 * Egasizlar fayli (fayl nomi → yozuvlar). Asosiy fayl buzilgan boʻlsa — oraliq fayldagi oxirgi toʻliq holat
 * (asosiy fayl yozilayotganda ilova yopilgan).
 */
export async function readOrphans(io: LocalIo): Promise<Orphans> {
  const main = await io.read<unknown>(ORPHANS_FILE, MISSING);
  if (isOrphans(main)) return main;
  if (main === MISSING) return {}; // yoʻq (chiqishda oʻchirilgan) — eskirgan oraliq fayl tiklanmaydi
  const temp = await io.read<unknown>(ORPHANS_TEMP, MISSING);
  return isOrphans(temp) ? temp : {};
}

/**
 * Egasizlar faylini xavfsiz yozish: yangi holat avval oraliq faylga toʻliq yoziladi, keyin asosiy faylga.
 * Istalgan paytda uzilsa ham ikkalasidan biri butun: eski holat (oraliq yozilmay qolgan) yoki yangi (asosiy buzilgan).
 */
async function writeOrphans(io: LocalIo, value: Orphans): Promise<void> {
  await io.write(ORPHANS_TEMP, value);
  await io.write(ORPHANS_FILE, value);
}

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
    const items = await serial(this.io, () => this.migrate(me));
    if (me === null) return null;
    const { mine, foreign } = splitByOwner(items, me, this.access);
    return { mine, foreign, owner: me };
  }

  /** Bir martalik: eski formatdagi (egasiz) yozuvlar xodimga bogʻlanadi yoki alohida saqlanadi. */
  private async migrate(me: number | null): Promise<T[]> {
    const raw = await this.io.read<T[]>(this.file, []);
    const marker = await this.io.read<Record<string, number>>(FORMAT_MARKER, {});
    if (marker[this.file]) return raw;
    const { items, orphans } = migrateLegacy(raw, me, this.access);
    if (orphans.length > 0) {
      // Oldingi koʻchirish belgi yozilmay uzilgan boʻlsa, xuddi shu egasizlar allaqachon qoʻshilgan — takrorlanmaydi
      const all = await readOrphans(this.io);
      const prev = all[this.file] ?? [];
      const seen = new Set(prev.map((x) => JSON.stringify(x)));
      const fresh = orphans.filter((x) => {
        const k = JSON.stringify(x);
        if (seen.has(k)) return false;
        seen.add(k);
        return true;
      });
      // Avval egasizlar (xavfsiz) yoziladi, keyin navbatdan olib tashlanadi — oraliqda uzilsa yozuv ikkalasida qoladi
      if (fresh.length > 0) await writeOrphans(this.io, { ...all, [this.file]: [...prev, ...fresh] });
    }
    if (raw.length > 0) await this.io.write(this.file, items);
    await this.io.write(FORMAT_MARKER, { ...marker, [this.file]: 1 });
    return items;
  }

  /** Faylga: joriy xodimniki + boshqalarniki (begona yozuv hech qachon jimgina oʻchmaydi). Yuklanmagan — yozilmaydi. */
  save(): Promise<void> {
    return serial(this.io, () => this.writeLoaded());
  }

  /** Faqat {@link serial} ichida: yozish paytidagi holat (oraliqda qoʻshilgan yozuv ham) faylga tushadi. */
  private async writeLoaded(): Promise<void> {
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

  /** Joriy xodimning yozuvlarini almashtirish (yuklanmagan — hech narsa). Roʻyxat oʻrnida oʻzgaradi. */
  replace(fn: (items: T[]) => T[]): void {
    if (this.mine !== null) this.mine.splice(0, this.mine.length, ...fn(this.mine));
  }

  /**
   * Barcha yozuvlarni (joriy va boshqa xodimlarniki) oʻzgartirib darhol faylga yozadi — navbat shu orada qayta
   * oʻqilgan/tozalangan boʻlsa ham (masalan, serverga yetgan yozuvni olib tashlash yoki yaratilgan chiqim id’sini eslab qolish).
   * Yuklanmagan boʻlsa — fayl toʻgʻridan-toʻgʻri oʻzgaradi va keyingi {@link load} uni qayta oʻqiydi.
   */
  rewrite(fn: (items: T[]) => T[]): Promise<void> {
    // Oʻqish-oʻzgartirish-yozish bitta navbatda (koʻchirish va save bilan) — parallel load()+add() yozuvi yoʻqolmaydi
    return serial(this.io, async () => {
      if (this.mine !== null) {
        this.mine.splice(0, this.mine.length, ...fn(this.mine));
        this.foreign = fn(this.foreign);
        await this.writeLoaded();
        return;
      }
      const raw = await this.io.read<T[]>(this.file, []);
      await this.io.write(this.file, fn(raw));
      const loaded = this.mine as T[] | null; // await davomida yuklangan boʻlishi mumkin
      if (loaded !== null) {
        // Shu orada navbat (oʻzgartirishdan oldingi fayldan) yuklandi va unga qoʻshilgan boʻlishi mumkin —
        // tashlab yubormaymiz: oʻzgartirish xotiradagiga ham qoʻllanadi va qayta yoziladi.
        loaded.splice(0, loaded.length, ...fn(loaded));
        this.foreign = fn(this.foreign);
        await this.writeLoaded();
        return;
      }
      this.reset(); // shu orada boshlangan oʻqish eski holatni olmasin
    });
  }

  /**
   * Yozuvni (egasi kim boʻlsa ham) roʻyxatga qoʻshib darhol faylga yozadi — roʻyxat shu orada qayta oʻqilgan/tozalangan
   * boʻlsa ham (masalan, server rad etgan amal xatolar roʻyxatiga navbatdan chiqishdan OLDIN tushishi kerak).
   * {@code key} boʻyicha allaqachon bor yozuv takrorlanmaydi (oraliqda uzilib qayta yuborilgan amal).
   */
  append(item: T, key: (item: T) => string): Promise<void> {
    return serial(this.io, async () => {
      const k = key(item);
      const has = (xs: readonly T[]) => xs.some((x) => key(x) === k);
      if (this.mine === null) {
        const raw = await this.io.read<T[]>(this.file, []);
        if (!has(raw)) await this.io.write(this.file, [...raw, item]);
        if ((this.mine as T[] | null) === null) {
          this.reset(); // shu orada boshlangan oʻqish eski holatni olmasin
          return;
        }
        // await davomida (yozishdan oldingi fayldan) yuklandi — xotiraga ham qoʻshiladi
      }
      const mine = this.mine as T[];
      if (has(mine) || has(this.foreign)) return;
      if (this.access.ownerOf(item) === this.owner) mine.push(item);
      else this.foreign.push(item);
      await this.writeLoaded();
    });
  }

  /**
   * Egasiz yozuvlarni joriy xodim oʻz zimmasiga oladi («Men yaratganman»): ular unga bogʻlanib navbatga qoʻshiladi.
   * {@code key} boʻyicha allaqachon bor (yoki roʻyxatda ikki marta kelgan) yozuv takrorlanmaydi.
   * Qaytaradi: haqiqatan qoʻshilganlar soni. Sessiya yoʻq — {@link SessionGoneError}.
   */
  async adopt(items: readonly T[], key: (item: T) => string): Promise<number> {
    const list = await this.load();
    const me = await this.me();
    if (this.mine !== list || me === null || me !== this.owner) throw new SessionGoneError();
    const have = new Set([...list, ...this.foreign].map(key));
    let added = 0;
    for (const it of items) {
      const k = key(it);
      if (have.has(k)) continue;
      have.add(k);
      list.push(this.access.assign(it, me));
      added++;
    }
    await this.save();
    return added;
  }

  /** Telefondagi jami (joriy + boshqa xodimlarniki), sessiyasiz ham. */
  async countAll(): Promise<number> {
    if (this.mine !== null) return this.mine.length + this.foreign.length;
    return (await this.io.read<T[]>(this.file, [])).length;
  }

  /** Aniq chiqishda: hammasi (boshqa xodimlarniki ham) oʻchiriladi. */
  async wipe(): Promise<void> {
    this.reset();
    await serial(this.io, async () => {
      this.reset();
      await this.io.write(this.file, []);
    });
  }
}

/** Sessiyasiz koʻchirishda egasi aniqlanmagan yozuvlar soni. */
export async function orphanCount(io: LocalIo): Promise<number> {
  const all = await readOrphans(io);
  return Object.values(all).reduce((n, list) => n + (Array.isArray(list) ? list.length : 0), 0);
}

/** Egasizlarni qabul qiladigan navbat (fayl nomi boʻyicha). */
export type OrphanTarget = { file: string; key: (item: unknown) => string; adopt: (items: unknown[]) => Promise<number> };

export function orphanTarget<T>(list: OwnedList<T>, key: (item: T) => string): OrphanTarget {
  return {
    file: list.file,
    key: (item) => key(item as T),
    adopt: (items) => list.adopt(items as T[], key),
  };
}

/**
 * Kirgandan keyin «Men yaratganman — yuborish»: egasiz yozuvlar joriy xodimga bogʻlanib oʻz navbatiga qoʻshiladi
 * va egasizlar faylidan chiqariladi (avval navbatga yoziladi, keyin chiqariladi — oraliqda uzilsa ham yoʻqolmaydi,
 * qayta bosilsa takrorlanmaydi). Qaytaradi: navbatga haqiqatan qoʻshilgan yozuvlar soni. Sessiya yoʻq — {@link SessionGoneError}.
 */
export async function claimOrphans(io: LocalIo, targets: readonly OrphanTarget[]): Promise<number> {
  const all = await readOrphans(io);
  let n = 0;
  for (const t of targets) {
    const items = all[t.file];
    if (!Array.isArray(items) || items.length === 0) continue;
    n += await t.adopt(items);
    const done = new Set(items.map(t.key));
    await serial(io, async () => {
      const now = await readOrphans(io);
      const left = (now[t.file] ?? []).filter((x) => !done.has(t.key(x)));
      const next = { ...now };
      if (left.length > 0) next[t.file] = left;
      else delete next[t.file];
      await writeOrphans(io, next);
    });
  }
  return n;
}

/** «Oʻchirish»: egasiz yozuvlar telefondan oʻchiriladi. Qaytaradi: oʻchirilganlar (fayl nomi → yozuvlar; rasmlarni tozalash uchun). */
export function discardOrphans(io: LocalIo): Promise<Record<string, unknown[]>> {
  return serial(io, async () => {
    const all = await readOrphans(io);
    await writeOrphans(io, {});
    return all;
  });
}

/**
 * Navbatni boshidan tartib bilan yuboradi. {@code step}: "done" — yozuv navbatdan chiqadi, "stop" — toʻxtash (yozuv qoladi).
 * Faqat yuklangan xodim sessiyasida yuboriladi; sessiya almashgan, tugagan yoki navbat qayta oʻqilgan/tozalangan boʻlsa —
 * keyingisiga oʻtmaydi. Serverga yetgan ("done") yozuv esa shu holatda ham id boʻyicha fayldan olib tashlanadi
 * (aks holda qayta oʻqilgan navbat uni ikkinchi marta yuboradi).
 * {@code removed} — yozuv navbat faylidan haqiqatan chiqqandan KEYIN (masalan, uning rasmlarini oʻchirish:
 * oldinroq oʻchirilsa va fayl yozilmay ilova yopilsa, qayta yuboriladigan yozuv rasmsiz qoladi).
 */
export async function drain<T>(
  list: OwnedList<T>,
  me: () => Promise<number | null>,
  key: (item: T) => string,
  step: (item: T, alive: () => boolean) => Promise<"done" | "stop">,
  removed?: (item: T) => void,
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
    if (r === "stop") return;
    const k = key(next);
    await list.rewrite((xs) => xs.filter((x) => key(x) !== k));
    removed?.(next);
    if (list.generation !== gen) return;
  }
}

/**
 * Aniq chiqishda: roʻyxatlar xotirada tashlanadi va fayllar {@code removeFiles} bilan oʻchiriladi — {@link serial} ichida,
 * yaʼni navbatda turgan save/rewrite oʻchirishdan oldin tugaydi va keyin tozalangan faylni qayta tiklamaydi.
 */
export function wipeLocal(io: LocalIo, lists: readonly { reset(): void }[], removeFiles: () => void | Promise<void>): Promise<void> {
  lists.forEach((l) => l.reset()); // davom etayotgan yuborish keyingisiga oʻtmasin
  return serial(io, async () => {
    lists.forEach((l) => l.reset());
    await removeFiles();
  });
}
