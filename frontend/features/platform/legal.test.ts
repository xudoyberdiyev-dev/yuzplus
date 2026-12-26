import { describe, expect, it } from "vitest";
import uzLatn from "@/messages/uz-Latn/platform.json";
import ru from "@/messages/ru/platform.json";
import { acceptedPct, isoDate, nextPending, toNewLegal, validateLegal, type LegalForm, type PendingLegal } from "./legal";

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
});
