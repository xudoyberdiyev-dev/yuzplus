import { describe, expect, it } from "vitest";
import { isLate, lateCount, minutesSince } from "./model";

const NOW = Date.parse("2026-12-15T10:00:00Z");

describe("V1Y-3: panellar kuzatuvi — vaqt va kechikish", () => {
  it("qancha vaqtdan beri — daqiqa, manfiy emas, vaqt yoʻq — 0", () => {
    expect(minutesSince("2026-12-15T09:15:30Z", NOW)).toBe(44);
    expect(minutesSince("2026-12-15T10:05:00Z", NOW)).toBe(0);
    expect(minutesSince(null, NOW)).toBe(0);
  });

  it("kechikish faqat berilgan vaqtdan oshganda; vaqt berilmagan — kechikmagan", () => {
    expect(isLate("2026-12-15T09:59:00Z", NOW)).toBe(true);
    expect(isLate("2026-12-15T10:01:00Z", NOW)).toBe(false);
    expect(isLate(null, NOW)).toBe(false);
  });

  it("kechikkanlar soni: taymerdan oshganlar + filial chegarasidan (ALERT) oshgan navbat", () => {
    const work = [{ deadline: "2026-12-15T09:00:00Z" }, { deadline: "2026-12-15T11:00:00Z" }, { deadline: null }];
    const waiting = [{ queue: { level: "ALERT" } }, { queue: { level: "WARN" } }, { queue: null }];
    expect(lateCount(work, waiting, NOW)).toBe(2);
    expect(lateCount([], [], NOW)).toBe(0);
  });
});
