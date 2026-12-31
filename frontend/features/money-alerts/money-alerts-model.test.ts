import { describe, expect, it } from "vitest";
import uzLatn from "@/messages/uz-Latn/moneyAlerts.json";
import ru from "@/messages/ru/moneyAlerts.json";
import { ALERT_KINDS, KIND_FILTERS, lateSharePct, parseKindFilter, reasonParts, showBadge } from "./money-alerts-model";

describe("Pul nazorati (AI2-2)", () => {
  it("tur filtri: notoʻgʻri qiymat — barchasi", () => {
    expect(parseKindFilter("PRICE_OFF")).toBe("PRICE_OFF");
    expect(parseKindFilter("X")).toBe("ALL");
    expect(parseKindFilter(null)).toBe("ALL");
    expect(KIND_FILTERS[0]).toBe("ALL");
  });

  it("toʻlov tarixi ulushi: yopilgan hujjat yoʻq — null; HALF_UP butun foiz", () => {
    expect(lateSharePct(0, 0)).toBeNull();
    expect(lateSharePct(null, null)).toBeNull();
    expect(lateSharePct(2, 1)).toBe(50);
    expect(lateSharePct(3, 1)).toBe(33);
    expect(lateSharePct(3, 2)).toBe(67);
    expect(lateSharePct(8, 1)).toBe(13);
    expect(lateSharePct(2, 5)).toBe(100);
  });

  it("sabab: qarz — kun, oldingi holatlar va 180 kunlik tarix", () => {
    expect(reasonParts({ kind: "DEBT_OVERDUE", days: 45, priorCount: 2, closedTotal: 4, lateClosed: 1 })).toEqual([
      { key: "debt", values: { days: 45 } },
      { key: "prior", values: { n: 2 } },
      { key: "history", values: { late: 1, total: 4, pct: 25 } },
    ]);
    expect(reasonParts({ kind: "DEBT_OVERDUE", days: 31, priorCount: 0, closedTotal: 0, lateClosed: 0 })).toEqual([
      { key: "debt", values: { days: 31 } },
    ]);
  });

  it("sabab: notoʻgʻri narx — tur, farq yoki ikkalasi", () => {
    expect(reasonParts({ kind: "PRICE_OFF", reason: "TYPE", priorCount: 0 }).map((p) => p.key)).toEqual(["priceType"]);
    expect(reasonParts({ kind: "PRICE_OFF", reason: "PRICE", pct: "5.11", priorCount: 0 })).toEqual([
      { key: "priceGap", values: { pct: "5,11" } },
    ]);
    expect(reasonParts({ kind: "PRICE_OFF", reason: "TYPE_PRICE", pct: "20", priorCount: 0 }).map((p) => p.key)).toEqual([
      "priceType",
      "priceGap",
    ]);
    expect(reasonParts({ kind: "BIG_DISCOUNT", pct: "12.50", priorCount: 0 })).toEqual([{ key: "discount", values: { pct: "12,5" } }]);
    expect(reasonParts({ kind: "CASH_UNHANDED", days: 3, priorCount: 0 })).toEqual([{ key: "cash", values: { days: 3 } }]);
  });

  it("nishon: faqat ruxsat va yangi ogohlantirish boʻlsa", () => {
    expect(showBadge(true, 3)).toBe(true);
    expect(showBadge(true, 0)).toBe(false);
    expect(showBadge(false, 3)).toBe(false);
    expect(showBadge(true, undefined)).toBe(false);
  });

  it("lugʻat: har tur va sabab kaliti ikkala tilda", () => {
    for (const k of KIND_FILTERS) {
      expect(uzLatn.kind[k]).toBeTruthy();
      expect(ru.kind[k]).toBeTruthy();
    }
    expect(ALERT_KINDS).toHaveLength(4);
    for (const k of ["debt", "prior", "history", "cash", "discount", "priceType", "priceGap"] as const) {
      expect(uzLatn.reason[k]).toBeTruthy();
      expect(ru.reason[k]).toBeTruthy();
    }
  });
});
