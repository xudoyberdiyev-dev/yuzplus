import { afterEach, describe, expect, it, vi } from "vitest";
import { navGroupOf, navItemOf, platformNav, readCollapsed, SIDEBAR_STORAGE, writeCollapsed } from "./platform-nav";

describe("SA-KARKAS chap menyu: rol ruxsatlari boʻyicha", () => {
  it("me yuklanmagan — menyu boʻsh", () => {
    expect(platformNav(undefined)).toEqual([]);
  });
  it("Egasi — barcha guruhlar tartibda", () => {
    const all = [
      "home.view",
      "companies.view",
      "support.work",
      "tariffs.view",
      "billing.view",
      "system.health",
      "audit.view",
      "staff.manage",
      "settings.manage",
    ];
    const groups = platformNav({ permissions: all });
    expect(groups.map((g) => g.title)).toEqual([null, "navGroupClients", "navGroupFinance", "navGroupSystem", "navGroupAdmin"]);
    expect(groups.flatMap((g) => g.items.map((i) => i.href))).toEqual([
      "/admin",
      "/admin/companies",
      "/admin/support",
      "/admin/tariffs",
      "/admin/billing",
      "/admin/health",
      "/admin/audit",
      "/admin/staff",
      "/admin/settings/announcements",
    ]);
  });
  it("Qoʻllab-quvvatlash — Moliya va Boshqaruv yoʻq, Tizimda faqat «Platforma holati»", () => {
    const groups = platformNav({ permissions: ["home.view", "companies.view", "support.work", "system.health"] });
    expect(groups.map((g) => g.title)).toEqual([null, "navGroupClients", "navGroupSystem"]);
    expect(groups[2]?.items.map((i) => i.key)).toEqual(["health"]);
  });
  it("Sotuv — Moliyada «Tariflar va modullar», Tizim yoʻq", () => {
    const groups = platformNav({ permissions: ["home.view", "companies.view", "tariffs.view", "billing.view", "support.work"] });
    expect(groups.map((g) => g.title)).toEqual([null, "navGroupClients", "navGroupFinance"]);
    expect(groups[2]?.items.map((i) => i.key)).toEqual(["tariffs", "billing"]);
  });
  it("breadcrumb uchun boʻlim bandi", () => {
    expect(navItemOf("billing")?.label).toBe("navBilling");
  });
  it("breadcrumb guruhi: dizayndagidek, Bosh sahifa va Kompaniyalar — guruhsiz", () => {
    expect(navGroupOf("billing")).toBe("navGroupFinance");
    expect(navGroupOf("support")).toBe("navGroupClients");
    expect(navGroupOf("audit")).toBe("navGroupSystem");
    expect(navGroupOf("tariffs")).toBe("navGroupFinance");
    expect(navGroupOf("health")).toBe("navGroupSystem");
    expect(navGroupOf("staff")).toBe("navGroupAdmin");
    expect(navGroupOf("settings")).toBeNull();
    expect(navGroupOf("companies")).toBeNull();
    expect(navGroupOf("home")).toBeNull();
  });
});

describe("yigʻilgan holat localStorage’da", () => {
  afterEach(() => {
    vi.restoreAllMocks();
    window.localStorage.removeItem(SIDEBAR_STORAGE);
  });
  it("yozish va oʻqish", () => {
    writeCollapsed(true);
    expect(window.localStorage.getItem(SIDEBAR_STORAGE)).toBe("1");
    expect(readCollapsed()).toBe(true);
    writeCollapsed(false);
    expect(readCollapsed()).toBe(false);
  });
  it("localStorage ishlamasa — xato chiqmaydi, holat xotirada", () => {
    vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
      throw new Error("quota");
    });
    vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new Error("denied");
    });
    expect(() => writeCollapsed(true)).not.toThrow();
    expect(readCollapsed()).toBe(true);
  });
});
