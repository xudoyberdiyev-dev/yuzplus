import type { components } from "@/lib/api/schema";

export type LaunchChecklist = components["schemas"]["LaunchChecklist"];
export type LaunchItem = components["schemas"]["LaunchItem"];

/** KOʻCH ustasi bilan toʻldirsa boʻladigan qadamlar (Excel / SmartUp / 1C dan koʻchirish). */
export const MIGRATION_STEPS: readonly LaunchItem["step"][] = ["PRODUCTS", "OPENING_STOCK", "CUSTOMERS"];

/** Birinchi bajarilmagan majburiy qadam — «Keyingi qadam» sifatida ajratiladi. */
export function nextStep(c: LaunchChecklist | undefined): LaunchItem | undefined {
  return c?.items.find((i) => !i.done && !i.optional);
}
