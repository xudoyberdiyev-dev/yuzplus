import { describe, expect, it } from "vitest";
import {
  defaultReplyNext,
  durationParts,
  groupTickets,
  replyNextOptions,
  slaLook,
  statusActions,
  canCustomerWrite,
  STATUS_LOOK,
  PRIORITY_LOOK,
} from "./support";
import { shortStamp } from "./support";
import uz from "@/messages/uz-Latn/platform.json";
import ru from "@/messages/ru/platform.json";

describe("SA5-1 qoʻllab-quvvatlash modeli", () => {
  it("SLA belgisi faqat ogohlantirishda: kam qoldi — warning, oʻtdi — danger", () => {
    expect(slaLook("OVERDUE")?.tone).toBe("danger");
    expect(slaLook("SOON")?.tone).toBe("warning");
    expect(slaLook("OK")).toBeNull();
    expect(slaLook("MET")).toBeNull();
  });

  it("davomiylik qismlari", () => {
    expect(durationParts(-25)).toEqual({ d: 0, h: 0, m: 25 });
    expect(durationParts(125)).toEqual({ d: 0, h: 2, m: 5 });
    expect(durationParts(-4400)).toEqual({ d: 3, h: 0, m: 0 });
  });

  it("guruhlar: ochiq va hal qilingan", () => {
    const g = groupTickets([{ status: "NEW" }, { status: "RESOLVED" }, { status: "WAITING" }, { status: "CLOSED" }] as const);
    expect(g.open.map((r) => r.status)).toEqual(["NEW", "WAITING"]);
    expect(g.done.map((r) => r.status)).toEqual(["RESOLVED", "CLOSED"]);
  });

  it("holat oʻtishlari backend qoidasi bilan bir xil", () => {
    expect(statusActions("IN_PROGRESS", true)).toEqual(["WAITING", "RESOLVED"]);
    expect(statusActions("IN_PROGRESS", false)).toEqual(["WAITING"]);
    expect(statusActions("RESOLVED", true)).toEqual(["IN_PROGRESS", "CLOSED"]);
    expect(statusActions("RESOLVED", false)).toEqual(["IN_PROGRESS"]);
    expect(statusActions("CLOSED", true)).toEqual([]);
    expect(replyNextOptions(false)).not.toContain("RESOLVED");
    expect(defaultReplyNext("NEW")).toBe("IN_PROGRESS");
    expect(canCustomerWrite("CLOSED")).toBe(false);
    expect(canCustomerWrite("RESOLVED")).toBe(true);
  });

  it("har holat va ustuvorlik soʻzi ikki tilda bor", () => {
    for (const look of [...Object.values(STATUS_LOOK), ...Object.values(PRIORITY_LOOK)]) {
      expect(uz).toHaveProperty(look.key);
      expect(ru).toHaveProperty(look.key);
    }
  });
});

describe("shortStamp — roʻyxatdagi qisqa vaqt", () => {
  it("bugun — soat, boshqa kun — kun.oy (Toshkent vaqti)", () => {
    expect(shortStamp("2026-12-27T10:15:00Z", "27.12.2026")).toBe("15:15");
    expect(shortStamp("2026-11-24T10:15:00Z", "27.12.2026")).toBe("24.11");
    // UTC 20:00 — Toshkentda ertasi kun
    expect(shortStamp("2026-12-26T20:00:00Z", "27.12.2026")).toBe("01:00");
  });
});
