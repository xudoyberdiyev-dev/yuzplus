import { describe, expect, it } from "vitest";
import { formatCountdown } from "./session-guard";

describe("SA1-4: harakatsizlik sanagichi", () => {
  it("«0:58» koʻrinishi, manfiy — 0:00", () => {
    expect(formatCountdown(58_000)).toBe("0:58");
    expect(formatCountdown(60_000)).toBe("1:00");
    expect(formatCountdown(1_200)).toBe("0:02");
    expect(formatCountdown(-5)).toBe("0:00");
  });
});
