import { describe, expect, it } from "vitest";
import uzLatn from "@/messages/uz-Latn/platform.json";
import ru from "@/messages/ru/platform.json";
import {
  acceptedPct,
  draftToForm,
  isoDate,
  legalPdfUrl,
  nextPending,
  platformLegalPdfUrl,
  sortCurrent,
  toDraftInput,
  toNewLegal,
  validateLegal,
  type LegalForm,
  type PendingLegal,
} from "./legal";

const form: LegalForm = { version: "2.2", effectiveOn: "2027-01-01", summary: "Narxlar", summaryRu: "", body: "Matn", bodyRu: "" };

function pending(id: number, blocking: boolean): PendingLegal {
  return { id, kind: "OFFER", version: "2." + id, effectiveOn: "2027-01-01", blocking, changes: [], body: "Matn" };
}

describe("SA6-6: hujjat versiyalari", () => {
  it("kuchga kirish sanasi eng erta sanadan (bugun + 30 kun) oldin boʻlsa — xato", () => {
    expect(validateLegal(form, "2026-12-25")).toEqual([]);
    expect(validateLegal({ ...form, effectiveOn: "2026-12-20" }, "2026-12-25")).toEqual(["effectiveOn"]);
    expect(validateLegal({ ...form, version: "v2", summary: " ", body: "" }, "2026-12-25")).toEqual(["version", "summary", "body"]);
  });

  it("boʻsh ruscha matn yuborilmaydi; sana va foiz formatlari", () => {
    expect(toNewLegal("PRIVACY", { ...form, version: " 1.3 " })).toMatchObject({
      kind: "PRIVACY",
      version: "1.3",
      summaryRu: undefined,
      bodyRu: undefined,
    });
    expect(isoDate("2027-01-01")).toBe("01.01.2027");
    expect(acceptedPct(46, 49)).toBe(94);
    expect(acceptedPct(0, 0)).toBe(0);
  });

  it("kuchga kirgani har doim, rejalashtirilgani «Keyinroq» bosilmaguncha koʻrsatiladi", () => {
    expect(nextPending(undefined, [])).toBeNull();
    expect(nextPending([], [])).toBeNull();
    expect(nextPending([pending(2, false)], [2])).toBeNull();
    expect(nextPending([pending(2, false)], [])?.id).toBe(2);
    expect(nextPending([pending(2, false), pending(1, true)], [1, 2])?.id).toBe(1);
    // bir nechta rejalashtirilgan (server effectiveOn oʻsish tartibida) — birma-bir: «Keyinroq»dan keyin navbatdagisi
    expect(nextPending([pending(3, false), pending(4, false)], [])?.id).toBe(3);
    expect(nextPending([pending(3, false), pending(4, false)], [3])?.id).toBe(4);
  });

  it("matn kalitlari ikki tilda bir xil", () => {
    const keys = (o: object) => Object.keys(o).filter((k) => k.startsWith("lg") || k.startsWith("auditLegal"));
    expect(keys(ru).sort()).toEqual(keys(uzLatn).sort());
  });

  it("SA6-6b: qoralama — boʻsh maydonlar yuborilmaydi, tur faqat yaratishda; saqlangani formaga", () => {
    expect(toDraftInput("OFFER", { ...form, version: " ", summary: "", body: " Matn " })).toEqual({
      kind: "OFFER",
      version: undefined,
      effectiveOn: "2027-01-01",
      summaryLatn: undefined,
      summaryRu: undefined,
      bodyLatn: "Matn",
      bodyRu: undefined,
      rowVersion: undefined,
    });
    expect(toDraftInput(null, form, 3)).toMatchObject({ kind: undefined, version: "2.2", rowVersion: 3 });
    expect(
      draftToForm(
        {
          id: 1,
          kind: "OFFER",
          version: undefined,
          effectiveOn: undefined,
          summaryLatn: "Narxlar",
          rowVersion: 0,
          updatedAt: "2026-12-27T00:00:00Z",
        },
        "2027-01-26",
      ),
    ).toEqual({ version: "", effectiveOn: "2027-01-26", summary: "Narxlar", summaryRu: "", body: "", bodyRu: "" });
  });

  it("SA6-6b: amaldagi versiyalar tartibi va PDF manzillari", () => {
    const list = sortCurrent([
      { id: 3, kind: "PERSONAL_DATA", version: "1.0", effectiveOn: "2026-01-01" },
      { id: 1, kind: "OFFER", version: "2.1", effectiveOn: "2026-01-01" },
      { id: 2, kind: "PRIVACY", version: "1.3", effectiveOn: "2026-01-01" },
    ]);
    expect(list.map((c) => c.id)).toEqual([1, 2, 3]);
    expect(platformLegalPdfUrl(5)).toBe("/api/platform/legal/5/pdf");
    expect(platformLegalPdfUrl(5, "ru")).toBe("/api/platform/legal/5/pdf?lang=ru");
    expect(legalPdfUrl(5)).toBe("/api/legal/5/pdf");
  });

  it("SA6-6b: yangi matn kalitlari ikki tilda", () => {
    const keys = (o: object) => Object.keys(o).filter((k) => k.startsWith("wzOffer") || k.startsWith("wzLegal") || k.startsWith("lgDraft"));
    expect(keys(ru).sort()).toEqual(keys(uzLatn).sort());
    expect(keys(uzLatn).length).toBeGreaterThan(10);
  });
});
