import { describe, expect, it } from "vitest";
import { blocksFinish, checkTone, issueTone, needsCheck } from "./code-check-model";

describe("Asl Belgisi kod tekshiruvi", () => {
  it("natija ohangi: muammo > tekshirib boʻlmadi > toʻgʻri", () => {
    expect(checkTone({ problems: 3, unverified: 2 })).toBe("danger");
    expect(checkTone({ problems: 0, unverified: 2 })).toBe("warning");
    expect(checkTone({ problems: 0, unverified: 0 })).toBe("success");
  });

  it("«tekshirib boʻlmadi» — xato emas, ogohlantirish", () => {
    expect(issueTone("UNVERIFIED")).toBe("warning");
    expect(issueTone("NOT_FOUND")).toBe("danger");
    expect(issueTone("FOREIGN_OWNER")).toBe("danger");
    expect(issueTone("OK")).toBe("success");
  });

  it("faqat qatʼiy rejimda va aniq muammo yoki eskirgan natijada toʻxtatadi", () => {
    expect(blocksFinish({ strict: false, problems: 5, stale: true })).toBe(false);
    expect(blocksFinish({ strict: true, problems: 0, stale: false })).toBe(false);
    expect(blocksFinish({ strict: true, problems: 1, stale: false })).toBe(true);
    expect(blocksFinish({ strict: true, problems: 0, stale: true })).toBe(true);
  });

  it("qatʼiy rejimda tekshiruv yoʻq — yakunlash uchun tekshiruv kerak", () => {
    expect(needsCheck({ strict: true })).toBe(true);
    expect(needsCheck({ strict: false })).toBe(false);
    expect(needsCheck(undefined)).toBe(false);
  });
});
