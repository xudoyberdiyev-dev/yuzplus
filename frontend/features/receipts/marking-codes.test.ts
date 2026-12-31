import { describe, expect, it } from "vitest";
import ru from "@/messages/ru/receipts.json";
import uz from "@/messages/uz-Latn/receipts.json";
import {
  CODE_FILTER_STATUSES,
  CODE_STATUS_ICON,
  CODE_STATUS_TONE,
  codesQuery,
  canAddCodes,
  canRemoveCode,
  cleanScan,
  codesTotals,
  importErrors,
  markingCodesShown,
  markingWarningKey,
} from "./marking-codes-model";

describe("MK1 kirimdagi markirovka kodlari", () => {
  it("blok faqat kalit, modul va markirovkali qator boʻlsa koʻrinadi", () => {
    const lines = [{ marked: false }, { marked: true }];
    expect(markingCodesShown({ newFeatures: true, markingModule: true, lines })).toBe(true);
    expect(markingCodesShown({ newFeatures: false, markingModule: true, lines })).toBe(false);
    expect(markingCodesShown({ newFeatures: true, markingModule: false, lines })).toBe(false);
    expect(markingCodesShown({ newFeatures: true, markingModule: true, lines: [{ marked: false }, {}] })).toBe(false);
  });

  it("kod qoʻshish: qabul ruxsati bilan, faqat qabul qilingan / oʻtkazilgan kirimga", () => {
    expect(canAddCodes("DRAFT", true)).toBe(false);
    expect(canAddCodes("ACCEPTED", true)).toBe(true);
    expect(canAddCodes("POSTED", true)).toBe(true);
    expect(canAddCodes("CANCELLED", true)).toBe(false);
    expect(canAddCodes("ACCEPTED", false)).toBe(false);
  });

  it("olib tashlash: faqat qabul qilingan kirim va «Omborda» kod", () => {
    expect(canRemoveCode("ACCEPTED", "IN_STOCK", true)).toBe(true);
    expect(canRemoveCode("POSTED", "IN_STOCK", true)).toBe(true);
    expect(canRemoveCode("POSTED", "RESERVED", true)).toBe(false);
    expect(canRemoveCode("DRAFT", "IN_STOCK", true)).toBe(false);
    expect(canRemoveCode("ACCEPTED", "SHIPPED_CUSTOMER", true)).toBe(false);
    expect(canRemoveCode("ACCEPTED", "IN_STOCK", false)).toBe(false);
  });

  it("markirovka ogohlantirishi: ikki kalit, qolgani — yoʻq", () => {
    expect(markingWarningKey("marking.notInRegistry")).toBe("notInRegistry");
    expect(markingWarningKey("marking.registryMismatch")).toBe("registryMismatch");
    expect(markingWarningKey(null)).toBeNull();
    expect(markingWarningKey("boshqa")).toBeNull();
  });

  it("jami: miqdor, kodlar va qolgani (manfiy emas)", () => {
    expect(codesTotals([])).toEqual({ qty: 0, codes: 0, left: 0 });
    expect(
      codesTotals([
        { qty: 10, codes: 4 },
        { qty: 3, codes: 5 },
      ]),
    ).toEqual({ qty: 13, codes: 9, left: 4 });
  });

  it("skaner matni: chetdagi boʻshliq olib tashlanadi, GS saqlanadi, boʻsh — null", () => {
    expect(cleanScan("  \n")).toBeNull();
    expect(cleanScan(" 0104780011675089217HTFlJLN7jbo3\u001d91EE\r\n")).toBe("0104780011675089217HTFlJLN7jbo3\u001d91EE");
  });

  it("fayl natijasidan faqat xato qatorlar", () => {
    const rows = [
      { row: 2, code: "a", ok: true },
      { row: 3, code: "b", ok: false, errorCode: "markingCodes.duplicate", error: "Takror" },
    ];
    expect(importErrors({ rows }).map((r) => r.row)).toEqual([3]);
  });

  it("har holat uchun rang va uch tilda soʻz bor", () => {
    for (const s of Object.keys(CODE_STATUS_TONE)) {
      expect(uz.markingCodes.status).toHaveProperty(s);
      expect(ru.markingCodes.status).toHaveProperty(s);
    }
  });

  it("har holatda ikonka, rang va soʻz bor (holat = ikonka + soʻz + rang)", () => {
    for (const st of Object.keys(CODE_STATUS_TONE) as (keyof typeof CODE_STATUS_TONE)[]) {
      expect(CODE_STATUS_ICON[st]).toBeTruthy();
      expect(uz.markingCodes.status[st]).toBeTruthy();
      expect(ru.markingCodes.status[st]).toBeTruthy();
    }
    expect(CODE_FILTER_STATUSES).not.toContain("VOID");
  });

  it("roʻyxat soʻrovi: sahifa 0 dan, boʻsh qidiruv va nomaʼlum holat yuborilmaydi", () => {
    expect(codesQuery({ page: 1, size: 25, q: "  ", status: null })).toEqual({ page: 0, size: 25 });
    expect(codesQuery({ page: 3, size: 50, q: " S12AB ", status: "RESERVED" })).toEqual({
      page: 2,
      size: 50,
      q: "S12AB",
      status: "RESERVED",
    });
    expect(codesQuery({ page: 0, size: 25, q: "", status: "VOID" })).toEqual({ page: 0, size: 25 });
    expect(codesQuery({ page: 1, size: 25, q: "", status: "NOPE" })).toEqual({ page: 0, size: 25 });
  });

  it("yangi matnlar uch tilda va oʻrinbosarlar mos", () => {
    for (const k of [
      "search",
      "searchPlaceholder",
      "statusFilter",
      "allStatuses",
      "refreshFailed",
      "productDone",
      "productLeft",
    ] as const) {
      expect(uz.markingCodes[k]).toBeTruthy();
      expect(ru.markingCodes[k]).toBeTruthy();
    }
    expect(uz.markingCodes.productLeft).toContain("{left}");
    expect(ru.markingCodes.productLeft).toContain("{left}");
  });
});
