import { describe, expect, it } from "vitest";
import { afterLoginPath } from "./companies";

describe("afterLoginPath", () => {
  it("bitta kompaniya — toʻgʻridan-toʻgʻri ishga", () => {
    expect(afterLoginPath({ mustChangePassword: false, companies: 1 }, "/orders")).toBe("/orders");
    expect(afterLoginPath({ mustChangePassword: false }, "/")).toBe("/");
  });
  it("2+ kompaniya — tanlash sahifasi", () => {
    expect(afterLoginPath({ mustChangePassword: false, companies: 2 }, "/orders")).toBe("/select-company?next=%2Forders");
  });
  it("parol almashtirish birinchi", () => {
    expect(afterLoginPath({ mustChangePassword: true, companies: 3 }, "/")).toBe("/password");
  });
});
