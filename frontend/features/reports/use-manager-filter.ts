"use client";

// V2-M2: «Menejer» filtri — doira (filial, davr) almashganda eski roʻyxat koʻrsatilmaydi, tanlangan menejer yangi doirada
// boʻlmasa tozalanadi (boʻlsa — qoladi). Savdo, qaytarishlar va mijozlar qarzi sahifalari uchun umumiy.

import { useState } from "react";
import { keepManager } from "./manager-filter";

type Option = { id: number; name: string };

/**
 * Tanlov holati ({@code manager}) sahifada soʻrovdan oldin turadi (soʻrov parametri); bu hook soʻrovdan keyin chaqiriladi.
 * @param scope doira kaliti (masalan, filial id yoki «filial|dan|gacha»): almashsa — oldingi doira roʻyxati tashlanadi
 * @param managers joriy javobdagi menejerlar (server ularni menejer filtrisiz hisoblaydi); javob hali yoʻq — undefined
 * @returns tanlov roʻyxati uchun menejerlar: filtr almashganda (yangi javob kelguncha) shu doiraning oxirgi maʼlum roʻyxati
 */
export function useManagerScope(
  scope: string,
  managers: readonly Option[] | null | undefined,
  manager: string | null,
  setManager: (v: string | null) => void,
): readonly Option[] | null | undefined {
  const [known, setKnown] = useState(managers);
  const [knownScope, setKnownScope] = useState(scope);
  if (knownScope !== scope) {
    setKnownScope(scope);
    setKnown(managers);
  } else if (managers && managers !== known) {
    setKnown(managers);
  }
  if (managers) {
    const kept = keepManager(manager, managers);
    if (kept !== manager) setManager(kept);
  }
  return knownScope === scope ? known : managers;
}
