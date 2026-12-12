import { describe, expect, it } from "vitest";
import {
  approvalsTotal,
  attentionRank,
  directorAttention,
  foldKey,
  readFold,
  splitAttention,
  visibleApprovals,
  writeFold,
} from "./director-db2";
import type { AttentionRow } from "./director-home";

const row = (key: AttentionRow["key"], danger = false): AttentionRow => ({ key, value: "1", href: "/", money: false, danger });

describe("DB2 — direktor bosh sahifasi", () => {
  it("DB2-1: faqat soni > 0 boʻlgan maʼlum turlar, jami", () => {
    const rows = [
      { kind: "CASH_OUT", count: 3 },
      { kind: "YT", count: 0 },
      { kind: "DAY_CLOSE", count: 1 },
      { kind: "NOMAʼLUM", count: 5 },
    ];
    expect(visibleApprovals(rows).map((r) => r.kind)).toEqual(["CASH_OUT", "DAY_CLOSE"]);
    expect(approvalsTotal(rows)).toBe(4);
    expect(approvalsTotal([])).toBe(0);
  });

  it("DB2-3: tasdiq qatorlari DB2-1 ga oʻtadi, «br» chiqmaydi, xavf boʻyicha tartib", () => {
    const rows = [row("o1"), row("dir"), row("br"), row("cash"), row("ok"), row("exp", true), row("hc"), row("inc"), row("o4", true)];
    const out = directorAttention(rows, ["CASH_OUT", "ORDER", "WRITE_OFF", "INVENTORY"]).map((r) => r.key);
    expect(out).toEqual(["exp", "o4", "o1", "ok"]);
    // Tasdiq huquqi boʻlmasa — qator «Eʼtibor»da qoladi (masalan, Buxgalter: kassa chiqimini tasdiqlamaydi)
    expect(directorAttention([row("cash"), row("br")], []).map((r) => r.key)).toEqual(["cash"]);
  });

  it("xavf darajasi: qizil → sariq → maʼlumot", () => {
    expect(attentionRank(row("o4", true))).toBe(0);
    expect(attentionRank(row("o1"))).toBe(1);
    expect(attentionRank(row("ok"))).toBe(2);
  });

  it("koʻpi bilan 6 ta, qolgani «Yana N ta»", () => {
    const list = Array.from({ length: 9 }, (_, i) => i);
    expect(splitAttention(list, false)).toEqual({ shown: [0, 1, 2, 3, 4, 5], more: 3 });
    expect(splitAttention(list, true)).toEqual({ shown: list, more: 0 });
    expect(splitAttention([1, 2], false)).toEqual({ shown: [1, 2], more: 0 });
  });

  it("DB2-5: yopiq boʻlim holati foydalanuvchi boʻyicha eslab qolinadi", () => {
    expect(foldKey(7, "orders")).toBe("yuzplus.home.fold.7.orders");
    window.localStorage.clear();
    expect(readFold(7, "kk")).toBe(false);
    writeFold(7, "kk", true);
    expect(readFold(7, "kk")).toBe(true);
    expect(readFold(8, "kk")).toBe(false);
    writeFold(7, "kk", false);
    expect(readFold(7, "kk")).toBe(false);
  });
});
