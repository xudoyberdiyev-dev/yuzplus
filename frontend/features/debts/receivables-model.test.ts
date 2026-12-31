import { describe, expect, it } from "vitest";
import { cardTotals, fromTiyin, inAges, inTab, limitLeft, shareText, statusOf, sumOf, toTiyin, usedPct } from "./receivables-model";

const row = (b: Partial<Record<string, string>>, limit: string | null = null) => ({
  buckets: {
    debt: "0.00",
    advance: "0.00",
    overdue: "0.00",
    notDue: "0.00",
    d1to30: "0.00",
    d31to60: "0.00",
    d61to90: "0.00",
    d90plus: "0.00",
    ...b,
  } as Record<"debt" | "advance" | "overdue" | "notDue" | "d1to30" | "d31to60" | "d61to90" | "d90plus", string>,
  creditLimit: limit,
});

describe("mijozlar qarzi modeli", () => {
  it("tiyin hisobi", () => {
    expect(toTiyin("1250000.05")).toBe(125000005);
    expect(fromTiyin(-150)).toBe("-1.50");
    expect(sumOf(["0.10", "0.20"], (s) => s)).toBe("0.30");
  });

  it("holat va yorliqlar", () => {
    const od = row({ debt: "100.00", overdue: "40.00", d1to30: "40.00", notDue: "60.00" });
    const lim = row({ debt: "200.00", notDue: "200.00" }, "150.00");
    const adv = row({ advance: "50.00" });
    const zero = row({});
    expect(statusOf(od)).toBe("overdue");
    expect(statusOf(lim)).toBe("limit");
    expect(statusOf(adv)).toBe("adv");
    expect(statusOf(zero)).toBe("ok");
    expect([od, lim, adv, zero].filter((r) => inTab(r, "hide"))).toHaveLength(3);
    expect(inTab(lim, "limit")).toBe(true);
    expect(inTab(adv, "adv")).toBe(true);
    expect(inAges(od, ["d1to30"])).toBe(true);
    expect(inAges(lim, ["d1to30", "d90plus"])).toBe(false);
  });

  it("limit foizi va ulush", () => {
    expect(usedPct(row({ debt: "200.00" }, "150.00"))).toBe(133.3);
    expect(usedPct(row({ debt: "200.00" }))).toBeNull();
    expect(shareText("25.00", "200.00")).toBe("12,5%");
    expect(shareText("1.00", "0.00")).toBe("0%");
  });

  it("limitLeft boʻlsa holat va foiz ochiq buyurtmalarni ham hisobga oladi", () => {
    // qarz limitdan kam, lekin joʻnatilmagan buyurtmalar bilan oshgan
    const viaOrders = { ...row({ debt: "100.00", notDue: "100.00" }, "150.00"), limitLeft: "-30.00" };
    expect(statusOf(viaOrders)).toBe("limit");
    expect(inTab(viaOrders, "limit")).toBe(true);
    expect(usedPct(viaOrders)).toBe(120);
    // qarz + buyurtmalar limit ichida — oshmagan
    const okLeft = { ...row({ debt: "120.00", notDue: "120.00" }, "150.00"), limitLeft: "15.00" };
    expect(statusOf(okLeft)).toBe("ok");
    expect(inTab(okLeft, "limit")).toBe(false);
    expect(usedPct(okLeft)).toBe(90);
    // limitLeft null — eski mantiq
    const legacy = { ...row({ debt: "200.00", notDue: "200.00" }, "150.00"), limitLeft: null };
    expect(statusOf(legacy)).toBe("limit");
    expect(usedPct(legacy)).toBe(133.3);
  });

  it("avans > buyurtmalar: limitLeft limitdan katta — foydalanish 0%, manfiy emas", () => {
    // limit 100, qarz 0, avans 30, ochiq buyurtma 20 → limitLeft = 100 − (0 − 30) − 20 = 110
    const adv = { ...row({ advance: "30.00" }, "100.00"), limitLeft: "110.00" };
    expect(usedPct(adv)).toBe(0);
    expect(statusOf(adv)).toBe("adv");
    expect(inTab(adv, "limit")).toBe(false);
  });
});

describe("qarz kartochkasi", () => {
  const doc = (total: string, returned: string, paid: string, open: string) => ({
    branchId: 1,
    branch: "T",
    docType: "SV",
    docId: 1,
    docNumber: "SV-1",
    date: "2026-10-01",
    open,
    overdueDays: 0,
    total,
    returned,
    paid,
  });
  it("ochiq hujjatlar jami tiyinda", () => {
    expect(cardTotals([doc("100.10", "0.00", "50.05", "50.05"), doc("0.20", "0.10", "0.00", "0.10")])).toEqual({
      total: "100.30",
      returned: "0.10",
      paid: "50.05",
      open: "50.15",
    });
  });
  it("limitdan boʻsh yoki oshgan qism", () => {
    const b = (debt: string) => ({
      debt,
      advance: "0.00",
      overdue: "0.00",
      notDue: "0.00",
      d1to30: "0.00",
      d31to60: "0.00",
      d61to90: "0.00",
      d90plus: "0.00",
    });
    // serverdagi qiymat (ochiq buyurtmalar bilan) ishlatiladi — qarzdan qayta hisoblanmaydi
    expect(limitLeft({ buckets: b("80.00"), creditLimit: "100.00", limitLeft: "20.00" })).toEqual({ over: false, value: "20.00" });
    expect(limitLeft({ buckets: b("80.00"), creditLimit: "100.00", limitLeft: "-30.00" })).toEqual({ over: true, value: "30.00" });
    expect(limitLeft({ buckets: b("120.50"), creditLimit: "100.00", limitLeft: "-20.50" })).toEqual({ over: true, value: "20.50" });
    expect(limitLeft({ buckets: b("1.00"), creditLimit: null, limitLeft: null })).toEqual({ over: false, value: "0.00" });
    expect(limitLeft({ buckets: b("1.00"), creditLimit: "100.00" })).toEqual({ over: false, value: "0.00" });
  });
});
