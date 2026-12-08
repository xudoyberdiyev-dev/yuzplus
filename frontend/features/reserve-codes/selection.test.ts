import { describe, expect, it } from "vitest";
import {
  groupState,
  isPicked,
  matchScan,
  selectedTotal,
  setGroupIds,
  toggleCode,
  toggleGroup,
  toRequest,
  type Selection,
} from "./selection";

const A = { orderId: 1, productId: 10, batch: "A2311" };
const B = { orderId: 2, productId: 11, batch: "" };

describe("T8-3: zahira kodlar tanlovi", () => {
  it("guruh belgisi butun guruhni tanlaydi va qayta bosilsa bekor qiladi", () => {
    let s: Selection = {};
    s = toggleGroup(s, A, 100);
    expect(selectedTotal(s)).toBe(100);
    expect(groupState(s["1:10:A2311"])).toBe("all");
    s = toggleGroup(s, A, 100);
    expect(selectedTotal(s)).toBe(0);
  });

  it("guruh ichidan alohida kodlar — qisman holat; hammasi belgilansa «all» ga oʻtadi", () => {
    const all = [1, 2, 3];
    let s = toggleCode({}, A, 3, all, 2);
    expect(groupState(s["1:10:A2311"])).toBe("some");
    expect(isPicked(s["1:10:A2311"], 2)).toBe(true);
    s = toggleCode(s, A, 3, all, 1);
    s = toggleCode(s, A, 3, all, 3);
    expect(groupState(s["1:10:A2311"])).toBe("all");
    // «all» dan bittasini olib tashlash
    s = toggleCode(s, A, 3, all, 1);
    expect(toRequest(s)).toEqual({ ids: [2, 3], groups: [] });
  });

  it("soni boʻyicha va «Hech biri»", () => {
    let s = setGroupIds({}, A, 100, [1, 2, 3, 4]);
    expect(selectedTotal(s)).toBe(4);
    s = setGroupIds(s, A, 100, []);
    expect(s).toEqual({});
  });

  it("serverga: butun guruhlar va alohida kodlar", () => {
    let s = toggleGroup({}, A, 100);
    s = setGroupIds(s, B, 20, [7, 8]);
    expect(toRequest(s)).toEqual({ groups: [A], ids: [7, 8] });
    expect(selectedTotal(s)).toBe(102);
  });

  it("skaner: toʻliq GS1 kod, qavsli kod yoki seriya boʻyicha topadi", () => {
    const codes = [
      { id: 1, gtin: "04601234567893", serial: "21sQ8k1", scanned: "010460123456789321" + "21sQ8k1" + "\u001d93Ab1c" },
      { id: 2, gtin: "04601234567893", serial: "21aP0z7", scanned: "010460123456789321" + "21aP0z7" + "\u001d93Xy" },
    ];
    expect(matchScan(codes, "21aP0z7")?.id).toBe(2);
    expect(matchScan(codes, "01046012345678932121sQ8k1\u001d93Ab1c")?.id).toBe(1);
    expect(matchScan(codes, "(01)04601234567893(21)21aP0z7")?.id).toBe(2);
    expect(matchScan(codes, "nomaʼlum")).toBeNull();
    expect(matchScan(codes, "  ")).toBeNull();
  });
});
