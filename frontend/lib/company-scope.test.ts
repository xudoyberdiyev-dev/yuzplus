import { describe, expect, it } from "vitest";
import { COMPANY_SCOPE_KEY, syncCompanyScope } from "./company-scope";

function store(init: Record<string, string>) {
  const m = new Map(Object.entries(init));
  return {
    m,
    getItem: (k: string) => m.get(k) ?? null,
    setItem: (k: string, v: string) => void m.set(k, v),
    removeItem: (k: string) => void m.delete(k),
    key: (i: number) => [...m.keys()][i] ?? null,
    get length() {
      return m.size;
    },
  };
}

describe("syncCompanyScope", () => {
  it("birinchi marta 1-kompaniya — hech narsa oʻchmaydi", () => {
    const s = store({ "yuzplus-order-backup:5:new": "{}", "yuzplus-theme": "dark" });
    expect(syncCompanyScope(1, [s])).toBe(false);
    expect(s.m.get(COMPANY_SCOPE_KEY)).toBe("1");
    expect(s.m.has("yuzplus-order-backup:5:new")).toBe(true);
  });
  it("kompaniya almashdi — qoralama, filial, soʻnggi sahifalar oʻchadi; mavzu qoladi", () => {
    const s = store({
      [COMPANY_SCOPE_KEY]: "1",
      "yuzplus-order-backup:5:new": "{}",
      "yuzplus-branch": "{}",
      "yuzplus.recent": "[]",
      "yuzplus-theme": "dark",
      "yuzplus-login-remember": "ali",
    });
    const session = store({ "yuzplus-order-open": "{}" });
    expect(syncCompanyScope(2, [s, session])).toBe(true);
    expect([...s.m.keys()].sort()).toEqual([COMPANY_SCOPE_KEY, "yuzplus-login-remember", "yuzplus-theme"].sort());
    expect(session.m.size).toBe(0);
    expect(syncCompanyScope(2, [s])).toBe(false);
  });
});
