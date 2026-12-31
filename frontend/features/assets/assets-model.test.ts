import { describe, expect, it } from "vitest";
import uz from "@/messages/uz-Latn/assets.json";
import ru from "@/messages/ru/assets.json";
import { ASSET_STATUSES, assetStatus, dayText, movementText, placeLabel, canHold, validateAssetForm } from "./assets-model";

describe("V2-M1 inventar modeli", () => {
  it("shakl: boʻsh maydonlar majburiy, manfiy yoki notoʻgʻri qiymat rad etiladi", () => {
    const ok = { invNumber: "INV-1", name: "Noutbuk", category: "Kompyuter", cost: "1250000.50", branchId: "3" };
    expect(validateAssetForm(ok)).toEqual({});
    expect(validateAssetForm({ ...ok, cost: "0.00" })).toEqual({});
    expect(validateAssetForm({ invNumber: " ", name: "", category: "", cost: "", branchId: null })).toEqual({
      invNumber: "required",
      name: "required",
      category: "required",
      cost: "required",
      branchId: "required",
    });
    expect(validateAssetForm({ ...ok, cost: "-5.00" })).toEqual({ cost: "costInvalid" });
    expect(validateAssetForm({ ...ok, cost: "12a" })).toEqual({ cost: "costInvalid" });
  });

  it("topshirish: faqat buyum filiali yoki barcha filiallar xodimi", () => {
    expect(canHold({ branchId: 3, allBranches: false }, 3)).toBe(true);
    expect(canHold({ branchId: 4, allBranches: false }, 3)).toBe(false);
    expect(canHold({ branchId: null, allBranches: true }, 3)).toBe(true);
    expect(canHold({ branchId: undefined, allBranches: false }, 3)).toBe(false);
  });

  it("joyi: filial va xona", () => {
    expect(placeLabel({ branchName: "Toshkent", room: "2-xona" })).toBe("Toshkent · 2-xona");
    expect(placeLabel({ branchName: "Toshkent", room: undefined })).toBe("Toshkent");
  });

  it("holat: nomaʼlum qiymat — ishlayapti; har holatga uch tilda matn", () => {
    expect(assetStatus("REPAIR")).toBe("REPAIR");
    expect(assetStatus("X")).toBe("IN_USE");
    for (const s of ASSET_STATUSES) {
      expect(uz.status[s]).toBeTruthy();
      expect(ru.status[s]).toBeTruthy();
    }
  });

  it("tarix matni", () => {
    const label = (s: string) => `[${s}]`;
    const base = {};
    expect(movementText({ ...base, kind: "ISSUE", employeeName: "Ali" }, label)).toEqual({ key: "ISSUE", values: { to: "Ali" } });
    expect(movementText({ ...base, kind: "ISSUE", employeeName: "Ali", prevEmployeeName: "Vali" }, label)).toEqual({
      key: "ISSUE_FROM",
      values: { from: "Vali", to: "Ali" },
    });
    expect(movementText({ ...base, kind: "RETURN", prevEmployeeName: "Vali" }, label).key).toBe("RETURN");
    expect(movementText({ ...base, kind: "STATUS", statusFrom: "IN_USE", statusTo: "REPAIR" }, label).values).toEqual({
      from: "[IN_USE]",
      to: "[REPAIR]",
    });
    expect(movementText({ ...base, kind: "WRITE_OFF" }, label).key).toBe("WRITE_OFF");
    expect(Object.keys(uz.move).sort()).toEqual(Object.keys(ru.move).sort());
  });

  it("sana: ISO → KK.OO.YYYY", () => {
    expect(dayText("2026-03-15")).toBe("15.03.2026");
    expect(dayText(null)).toBe("—");
  });
});
