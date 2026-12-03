import { describe, expect, it } from "vitest";
import { cashierGroups } from "./cashier-dialog";

describe("cashierGroups (V1T-6)", () => {
  it("Kassir roli tepada, qolganlari rol nomi va ism boʻyicha", () => {
    const list = [
      { fullName: "Zafar", roleCode: "ACCOUNTANT", roleName: "Buxgalter" },
      { fullName: "Bobur", roleCode: "CASHIER", roleName: "Kassir" },
      { fullName: "Anvar", roleCode: "BRANCH_MANAGER", roleName: "Filial rahbari" },
      { fullName: "Aziz", roleCode: "CASHIER", roleName: "Kassir" },
      { fullName: "Akmal", roleCode: "ACCOUNTANT", roleName: "Buxgalter" },
    ];
    expect(cashierGroups(list).map((o) => o.fullName)).toEqual(["Aziz", "Bobur", "Akmal", "Zafar", "Anvar"]);
    expect(list[0]?.fullName).toBe("Zafar");
  });
});
