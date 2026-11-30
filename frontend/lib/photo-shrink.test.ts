import { describe, expect, it } from "vitest";
import { fitWithin, needsShrink, PHOTO_MAX_BYTES } from "./photo-shrink";

describe("EQ3 — haydovchi rasmi kichraytiriladi", () => {
  it("katta kamera rasmi 1600 px ga tushadi, nisbat saqlanadi", () => {
    expect(fitWithin(4000, 3000)).toEqual({ width: 1600, height: 1200 });
    expect(fitWithin(3000, 4000)).toEqual({ width: 1200, height: 1600 });
  });
  it("kichik rasm o'zgarmaydi", () => {
    expect(fitWithin(800, 600)).toEqual({ width: 800, height: 600 });
  });
  it("6 MB yoki HEIC rasm qayta kodlanadi, kichik JPEG — yo'q", () => {
    expect(needsShrink("image/jpeg", 6 * 1024 * 1024, 1200, 900)).toBe(true);
    expect(needsShrink("image/heic", 1000, 800, 600)).toBe(true);
    expect(needsShrink("image/jpeg", 4000 * 3000, 4000, 3000)).toBe(true);
    expect(needsShrink("image/jpeg", PHOTO_MAX_BYTES / 10, 1200, 900)).toBe(false);
  });
});
