import { describe, expect, it } from "vitest";
import {
  bannerAt,
  confirmWordOk,
  defaultNowText,
  durationParts,
  maintenancePeriod,
  toNewMaintenance,
  validateMaintenance,
  type MaintenanceForm,
} from "./maintenance";

const NOW = new Date("2026-12-12T10:00:00Z"); // Toshkent 15:00

const form = (over: Partial<MaintenanceForm> = {}): MaintenanceForm => ({
  startsAt: "2026-12-13T01:00",
  endsAt: "2026-12-13T03:00",
  messageLatn: "Tizimda texnik ishlar olib borilmoqda.",
  messageRu: "",
  reason: "",
  ...over,
});

describe("SA6-5: texnik ishlar formasi", () => {
  it("toʻgʻri forma — xatosiz, soʻrov Toshkent vaqtidan UTC ga", () => {
    expect(validateMaintenance(form(), NOW)).toEqual([]);
    expect(toNewMaintenance(form({ reason: "  Baza  " }))).toEqual({
      startsAt: "2026-12-12T20:00:00.000Z",
      endsAt: "2026-12-12T22:00:00.000Z",
      messageLatn: "Tizimda texnik ishlar olib borilmoqda.",
      messageRu: undefined,
      reason: "Baza",
    });
  });

  it("oʻtgan boshlanish, teskari davr, 72 soatdan uzun — period", () => {
    expect(validateMaintenance(form({ startsAt: "2026-12-12T14:00" }), NOW)).toContain("period");
    expect(validateMaintenance(form({ endsAt: "2026-12-13T00:30" }), NOW)).toContain("period");
    expect(validateMaintenance(form({ endsAt: "2026-12-16T01:01" }), NOW)).toContain("period");
    expect(validateMaintenance(form({ endsAt: "2026-12-16T01:00" }), NOW)).toEqual([]);
  });

  it("boʻsh sana va matn", () => {
    expect(validateMaintenance(form({ startsAt: "" }), NOW)).toContain("startsAt");
    expect(validateMaintenance(form({ messageLatn: "  " }), NOW)).toContain("textRequired");
    expect(validateMaintenance(form({ reason: "x".repeat(301) }), NOW)).toContain("tooLong");
  });

  it("tasdiq soʻzi: boʻsh joy va harf farqi hisobga olinmaydi, boshqa soʻz — yoʻq", () => {
    expect(confirmWordOk("  texnik   ISHLAR ", "Texnik ishlar")).toBe(true);
    expect(confirmWordOk("Технические работы", "Технические работы")).toBe(true);
    expect(confirmWordOk("Texnik", "Texnik ishlar")).toBe(false);
    expect(confirmWordOk("", "")).toBe(false);
  });

  it("davr, davomiylik va banner vaqti (Asia/Tashkent)", () => {
    expect(maintenancePeriod("2026-11-28T21:00:00Z", "2026-11-28T23:00:00Z")).toBe("29.11.2026, 02:00–04:00");
    expect(maintenancePeriod("2026-11-28T18:00:00Z", "2026-11-28T20:30:00Z")).toBe("28.11.2026, 23:00 – 29.11.2026, 01:30");
    expect(durationParts("2026-11-28T21:00:00Z", "2026-11-28T23:30:00Z")).toEqual({ hours: 2, minutes: 30 });
    expect(bannerAt("2026-11-28T21:00:00Z").toISOString()).toBe("2026-11-27T21:00:00.000Z");
  });
  it("«Hozir yoqish» standart matni — doim uz-Latn, daqiqa bilan", () => {
    expect(defaultNowText(45)).toBe("Tizimda shoshilinch texnik ishlar olib borilmoqda. Taxminan 45 daqiqada qayta ishga tushadi.");
  });
});
