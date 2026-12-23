import { describe, expect, it } from "vitest";
import uz from "@/messages/uz-Latn/assets.json";
import ru from "@/messages/ru/assets.json";
import { ASSET_STATUSES, assetStatus, dayText, movementText, placeLabel, totalCost } from "./assets-model";

describe("V2-M1 inventar modeli", () => {
  it("qiymatlar yigʻindisi tiyingacha aniq (float yoʻq)", () => {
    expect(totalCost([])).toBe("0.00");
    expect(totalCost([{ cost: "0.10" }, { cost: "0.20" }])).toBe("0.30");
    expect(totalCost([{ cost: "1250000.50" }, { cost: "99999999999999.99" }])).toBe("100000001250000.49");
  });

  it("joyi: filial va xona", () => {
    expect(placeLabel({ branchName: "Toshkent", room: "2-xona" })).toBe("Toshkent · 2-xona");
    expect(placeLabel({ branchName: "Toshkent", room: null })).toBe("Toshkent");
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
    const base = { employeeName: null, prevEmployeeName: null, statusFrom: null, statusTo: null };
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
