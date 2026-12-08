/**
 * T8-3: zahira kodlar tanlovi — guruh butunligicha («Zaxirada» dagi hamma kodlari) yoki guruh ichidan alohida kodlar.
 * Serverga {ids, groups} boʻlib ketadi: butun guruhlar ochilmasdan ham tanlanadi (kodlarini yuklash shart emas).
 */
export type GroupKey = { orderId: number; productId: number; batch: string };

export type GroupPick = { key: GroupKey; inReserve: number } & ({ mode: "all" } | { mode: "some"; ids: number[] });

export type Selection = Record<string, GroupPick>;

export function groupId(k: GroupKey): string {
  return `${k.orderId}:${k.productId}:${k.batch}`;
}

/** Guruhdan tanlangan kodlar soni. */
export function pickedCount(p: GroupPick | undefined): number {
  if (!p) return 0;
  return p.mode === "all" ? p.inReserve : p.ids.length;
}

export function selectedTotal(s: Selection): number {
  return Object.values(s).reduce((n, p) => n + pickedCount(p), 0);
}

/** Guruh belgisi: hammasi / qisman / yoʻq. */
export function groupState(p: GroupPick | undefined): "all" | "some" | "none" {
  const n = pickedCount(p);
  if (!p || n === 0) return "none";
  return n >= p.inReserve ? "all" : "some";
}

export function toggleGroup(s: Selection, key: GroupKey, inReserve: number): Selection {
  const id = groupId(key);
  const next = { ...s };
  if (groupState(s[id]) === "all" || inReserve === 0) delete next[id];
  else next[id] = { key, inReserve, mode: "all" };
  return next;
}

/** Guruh ichida aniq kodlar toʻplamini oʻrnatadi (hammasi boʻlsa — «all» ga, hech biri — oʻchiriladi). */
export function setGroupIds(s: Selection, key: GroupKey, inReserve: number, ids: number[]): Selection {
  const id = groupId(key);
  const next = { ...s };
  const uniq = [...new Set(ids)];
  if (uniq.length === 0) delete next[id];
  else if (uniq.length >= inReserve) next[id] = { key, inReserve, mode: "all" };
  else next[id] = { key, inReserve, mode: "some", ids: uniq };
  return next;
}

/** Guruh ichidagi kod tanlanganmi (guruh «all» boʻlsa — hamma «Zaxirada» dagisi). */
export function isPicked(p: GroupPick | undefined, codeId: number): boolean {
  if (!p) return false;
  return p.mode === "all" ? true : p.ids.includes(codeId);
}

export function toggleCode(s: Selection, key: GroupKey, inReserve: number, all: number[], codeId: number): Selection {
  const p = s[groupId(key)];
  const current = !p ? [] : p.mode === "all" ? all : p.ids;
  const ids = current.includes(codeId) ? current.filter((x) => x !== codeId) : [...current, codeId];
  return setGroupIds(s, key, inReserve, ids);
}

/** Serverga: butun guruhlar va alohida kodlar. */
export function toRequest(s: Selection): { ids: number[]; groups: GroupKey[] } {
  const ids: number[] = [];
  const groups: GroupKey[] = [];
  for (const p of Object.values(s)) {
    if (p.mode === "all") groups.push(p.key);
    else ids.push(...p.ids);
  }
  return { ids, groups };
}

/**
 * Skaner/qoʻlda kiritilgan qatordan kodni topadi: toʻliq skan (GS bilan yoki usiz), qavsli kod yoki faqat seriya.
 * Topilmasa — null.
 */
export function matchScan<T extends { serial: string; scanned: string; gtin: string }>(codes: T[], raw: string): T | null {
  const v = raw.replace(/[\u001d\s]/g, "").trim();
  if (!v) return null;
  const exact = codes.find((c) => c.serial === v || c.scanned.replace(/\u001d/g, "") === v);
  if (exact) return exact;
  // GS1: 01 + GTIN(14) + 21 + seriya … yoki (01)…(21)…
  const plain = v.replace(/[()]/g, "");
  const hit = codes.filter((c) => plain.startsWith(`01${c.gtin}21${c.serial}`));
  return hit.length === 1 ? hit[0] : (hit.sort((a, b) => b.serial.length - a.serial.length)[0] ?? null);
}
