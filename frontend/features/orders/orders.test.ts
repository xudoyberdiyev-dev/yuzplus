import { createTranslator } from "next-intl";
import { describe, expect, it } from "vitest";
import { uzLatn } from "@/i18n/messages.generated";
import { canApprove, canCancelOrder, codesExportUrl } from "./api";
import { codeText, confirmText, counterText } from "./marking-page";
import { statusTabs, tabSummary } from "./orders-page";
import { groupByStage, sinceText, type MonitorCard } from "./monitor-page";
import { clockLeft, timerText } from "./picking-page";
import { placesText } from "./shipments-model";

const t = createTranslator({ locale: "uz-Latn", messages: uzLatn, namespace: "orders" });

const none = { own: false, cancel: false, manage: false, cancelPick: false };

describe("buyurtma qoidalari (server bilan bir xil)", () => {
  it("bekor qilish", () => {
    expect(canCancelOrder("DRAFT", { ...none, own: true, cancel: true })).toBe(true);
    expect(canCancelOrder("DRAFT", { ...none, cancel: true })).toBe(false);
    expect(canCancelOrder("PENDING_APPROVAL", { ...none, manage: true })).toBe(true);
    expect(canCancelOrder("QUEUED", { ...none, own: true, cancel: true })).toBe(false);
    expect(canCancelOrder("LOADING", { ...none, cancelPick: true })).toBe(true);
    expect(canCancelOrder("IN_TRANSIT", { own: true, cancel: true, manage: true, cancelPick: true })).toBe(false);
  });

  it("tasdiq darajasi", () => {
    expect(canApprove("BRANCH", true, false)).toBe(true);
    expect(canApprove("DIRECTOR", true, false)).toBe(false);
    expect(canApprove("DIRECTOR", false, true)).toBe(true);
    expect(canApprove(null, true, true)).toBe(false);
  });
});

describe("timerText", () => {
  it("qolgan va kechikkan vaqt", () => {
    const now = new Date("2026-11-01T10:00:00Z");
    expect(timerText(new Date("2026-11-01T10:12:05Z"), now, t)).toEqual({ text: "12:05", late: false });
    expect(timerText(new Date("2026-11-01T09:57:30Z"), now, t)).toEqual({ text: "Kechikdi: 3 daqiqa", late: true });
  });
});

describe("clockLeft (Yigʻuvchi paneli taymeri)", () => {
  it("qolgan MM:SS va kechikish +MM:SS", () => {
    const now = new Date("2026-11-01T10:00:00Z");
    expect(clockLeft(new Date("2026-11-01T10:12:05Z"), now)).toEqual({ text: "12:05", over: false });
    expect(clockLeft(new Date("2026-11-01T10:00:09Z"), now)).toEqual({ text: "00:09", over: false });
    expect(clockLeft(new Date("2026-11-01T09:57:30Z"), now)).toEqual({ text: "+02:30", over: true });
  });
});

describe("markirovka hisoblagichi", () => {
  it("O16: quti (SSCC) va ochiq donalar — «3 quti (300 dona) + 10 dona = 310 / 310»", () => {
    expect(counterText({ boxCodes: 3, boxUnits: 300, unitCodes: 10, scannedQty: 310, neededQty: 310 }, t)).toBe(
      "3 quti (300 dona) + 10 dona = 310 / 310",
    );
    expect(counterText({ boxCodes: 0, boxUnits: 0, unitCodes: 1, scannedQty: 1, neededQty: 2 }, t)).toBe("1 / 2 dona");
  });

  it("kod qatori: quti — SSCC va dona soni", () => {
    expect(codeText({ serial: "047800116744728760", batch: "LOT-A", kind: "AGGREGATE", units: 100 }, t)).toBe(
      "047800116744728760 · LOT-A · SSCC · quti (100 dona)",
    );
    expect(codeText({ serial: "7HTFlJLN7jbo3", batch: "LOT-A", kind: "UNIT", units: 1 }, t)).toBe("7HTFlJLN7jbo3 · LOT-A · dona");
  });
});

describe("monitor", () => {
  const card = (id: number, status: MonitorCard["status"], since: string, late = false, stale = false): MonitorCard => ({
    id,
    number: `BY-TSH-${id}`,
    customer: "Dorixona",
    status,
    lines: 1,
    totalQty: 1,
    marked: false,
    timeGiven: true,
    since,
    late,
    stale,
    total: "1000.00",
  });

  it("ustunlar: kechikkanlar tepada, keyin eng eski", () => {
    const g = groupByStage([
      card(1, "QUEUED", "2026-11-01T09:00:00Z"),
      card(2, "QUEUED", "2026-11-01T08:00:00Z"),
      card(3, "QUEUED", "2026-11-01T10:00:00Z", true),
      card(4, "PICKING", "2026-11-01T10:00:00Z"),
    ]);
    expect(g.QUEUED.map((c) => c.id)).toEqual([3, 2, 1]);
    expect(g.PICKING.map((c) => c.id)).toEqual([4]);
    expect(g.LOADING).toEqual([]);
  });

  it("holatda turgan vaqt", () => {
    const now = new Date("2026-11-03T12:00:00Z");
    expect(sinceText(new Date("2026-11-03T11:15:00Z"), now, t)).toBe("45 daqiqa");
    expect(sinceText(new Date("2026-11-03T08:50:00Z"), now, t)).toBe("3 soat 10 daqiqa");
    expect(sinceText(new Date("2026-11-01T08:00:00Z"), now, t)).toBe("2 kun 4 soat");
  });
});

describe("reys joylari (E6: sigʻimsiz)", () => {
  it("faqat joylar soni koʻrsatiladi", () => {
    expect(placesText(7, t)).toBe("7 joy");
  });
});

describe("codesExportUrl", () => {
  it("faqat berilgan filtrlar", () => {
    expect(codesExportUrl({})).toBe("/api/marking/codes/export");
    expect(codesExportUrl({ orderId: 7 })).toBe("/api/marking/codes/export?orderId=7");
    expect(codesExportUrl({ today: true, mine: true, q: " ab1 " })).toBe("/api/marking/codes/export?today=true&mine=true&q=ab1");
  });
});

describe("buyurtma holat yorliqlari", () => {
  const counts = [
    { count: 3, total: "3500.00" },
    { status: "DRAFT" as const, count: 1, total: "500.00" },
    { status: "CANCELLED" as const, count: 2, total: "3000.00" },
  ];

  it("«Hammasi» birinchi, har yorliqda soni; tanlangan yorliq ostida summasi", () => {
    expect(statusTabs(counts, t).map((t) => [t.key, t.label, t.count])).toEqual([
      ["ALL", "Hammasi", 3],
      ["DRAFT", "Qoralama", 1],
      ["CANCELLED", "Bekor qilingan", 2],
    ]);
    expect(tabSummary(counts, null, t)).toBe("Hammasi: 3 ta · 3\u00a0500,00 soʻm");
    expect(tabSummary(counts, "CANCELLED", t)).toBe("Bekor qilingan: 2 ta · 3\u00a0000,00 soʻm");
  });
});

describe("markirovkasiz qatorlar tasdigʻi (E1)", () => {
  it("tasdiqlangan / jami", () => {
    expect(confirmText([{ confirmed: true }, { confirmed: false }], t)).toBe("1 / 2 qator tasdiqlandi");
    expect(confirmText([{ confirmed: true }], t)).toBe("1 / 1 qator tasdiqlandi");
  });
});
