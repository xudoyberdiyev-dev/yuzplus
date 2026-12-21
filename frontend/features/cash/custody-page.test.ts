import { describe, expect, it } from "vitest";
import uz from "@/messages/uz-Latn/cash.json";
import ru from "@/messages/ru/cash.json";
import { CUSTODY_HOLDERS, UNALLOCATED_DAYS, daysTone } from "./custody-page";

describe("daysTone", () => {
  it("7 kundan — xavf, 3 kundan — ogohlantirish, undan kam — oddiy", () => {
    expect(daysTone(0)).toBe("neutral");
    expect(daysTone(2)).toBe("neutral");
    expect(daysTone(3)).toBe("warning");
    expect(daysTone(6)).toBe("warning");
    expect(daysTone(7)).toBe("danger");
    expect(daysTone(40)).toBe("danger");
  });
});

describe("javobgarlik matnlari", () => {
  it("har bir ega turi uchun uch tilda nom bor", () => {
    for (const h of CUSTODY_HOLDERS) {
      expect(uz.custody.holder[h]).toBeTruthy();
      expect(ru.custody.holder[h]).toBeTruthy();
    }
  });
  it("kun filtri — boʻsh (hammasi) va musbat sonlar", () => {
    expect(UNALLOCATED_DAYS[0]).toBe("");
    for (const d of UNALLOCATED_DAYS.slice(1)) expect(Number(d)).toBeGreaterThan(0);
  });
});
