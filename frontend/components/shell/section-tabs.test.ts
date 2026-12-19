import { describe, expect, it } from "vitest";
import { sectionTabsFor } from "./hub-tabs";

describe("UI-1 boʻlim yorliqlari", () => {
  const all = [
    "cash.view",
    "bank.view",
    "payments.view",
    "cdebt.view",
    "sdebt.view",
    "recon.view",
    "transfer.view",
    "settings.view",
    "audit.view",
  ];

  it("birlashgan band sahifasida — yorliqlar", () => {
    expect(sectionTabsFor("/bank", all, "director")?.tabs.map((t) => t.href)).toEqual(["/cash", "/bank", "/payments"]);
    expect(sectionTabsFor("/bonuses", all, "director")?.hub).toBe("debts");
    expect(sectionTabsFor("/settings/audit", all, "director")?.hub).toBe("settings");
  });

  it("oddiy sahifa, oʻz yorliqlari bor boʻlim va bitta yorliq — qator yoʻq", () => {
    expect(sectionTabsFor("/orders", all, "director")).toBeNull();
    expect(sectionTabsFor("/zone-transfers", all, "director")).toBeNull();
    expect(sectionTabsFor("/cash", ["cash.view"], "cashier")).toBeNull();
  });
});
