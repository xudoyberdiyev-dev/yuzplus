import { describe, expect, it } from "vitest";
import { daysText } from "@/features/reports/stuck-orders";
import type { OrdersT } from "./i18n";
import { holdReasonsFor, waitText } from "./queue";
import { slaValid } from "./queue-sla";

const t = ((key: string, v?: Record<string, number>) => `${key}:${JSON.stringify(v ?? {})}`) as unknown as OrdersT;

describe("NQ navbat", () => {
  it("kutish matni: daqiqa → soat → kun va soat", () => {
    expect(waitText(45, t)).toBe('queue.waitMin:{"n":45}');
    expect(waitText(60, t)).toBe('queue.waitHours:{"n":1}');
    expect(waitText(23 * 60 + 59, t)).toBe('queue.waitHours:{"n":23}');
    expect(waitText(48 * 60, t)).toBe('queue.waitDays:{"n":2}');
    expect(waitText(50 * 60 + 30, t)).toBe('queue.waitDaysHours:{"d":2,"h":2}');
    expect(waitText(-5, t)).toBe('queue.waitMin:{"n":0}');
  });

  it("toʻxtatish sabablari rol boʻyicha", () => {
    expect(holdReasonsFor({ warehouse: true, sales: false, manage: false })).toEqual(["NO_STOCK", "OTHER"]);
    expect(holdReasonsFor({ warehouse: false, sales: true, manage: false })).toEqual(["CUSTOMER_ASKED", "OTHER"]);
    expect(holdReasonsFor({ warehouse: false, sales: false, manage: true })).toEqual(["NO_STOCK", "CUSTOMER_ASKED", "OTHER"]);
    expect(holdReasonsFor({ warehouse: false, sales: false, manage: false })).toEqual([]);
  });

  it("chegaralar: 1 ≤ sariq < qizil ≤ 720", () => {
    expect(slaValid("24", "48")).toBe(true);
    expect(slaValid("0", "48")).toBe(false);
    expect(slaValid("24", "24")).toBe(false);
    expect(slaValid("24", "721")).toBe(false);
    expect(slaValid("2,5", "48")).toBe(false);
    expect(slaValid("", "48")).toBe(false);
  });

  it("oʻrtacha kun vergul bilan", () => {
    expect(daysText("1.3")).toBe("1,3");
  });
});
