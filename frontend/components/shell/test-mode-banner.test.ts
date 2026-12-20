import { describe, expect, it } from "vitest";
import { tashkentDay } from "./test-mode-banner";

describe("tashkentDay", () => {
  it("Toshkent vaqti bilan sanani beradi (UTC 19:30 — Toshkentda ertasi kun)", () => {
    expect(tashkentDay(new Date("2026-12-20T19:30:00Z"))).toBe("2026-12-21");
    expect(tashkentDay(new Date("2026-12-20T18:59:00Z"))).toBe("2026-12-20");
  });
});
