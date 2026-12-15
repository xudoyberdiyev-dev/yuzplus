/** V1Y-3 (K3): panellar kuzatuvi — sof hisob-kitoblar (vaqt va kechikish). Yangi biznes qoidasi yoʻq: faqat mavjud chegaralar. */

/** Oʻtgan daqiqalar (manfiy emas; vaqt yoʻq — 0). */
export function minutesSince(iso: string | null | undefined, now: number): number {
  if (!iso) return 0;
  return Math.max(0, Math.floor((now - new Date(iso).getTime()) / 60_000));
}

/** Berilgan vaqtdan (taymer) oshganmi; vaqt berilmagan boʻlsa — yoʻq. */
export function isLate(deadline: string | null | undefined, now: number): boolean {
  return Boolean(deadline) && new Date(deadline as string).getTime() < now;
}

/** Kechikkanlar: jarayondagilar — taymerdan oshgani; navbatdagilar — filial kutish chegarasidan («ALERT», NQ) oshgani. */
export function lateCount(
  work: readonly { deadline?: string | null }[],
  waiting: readonly { queue?: { level: string } | null }[],
  now: number,
): number {
  return work.filter((w) => isLate(w.deadline, now)).length + waiting.filter((w) => w.queue?.level === "ALERT").length;
}
