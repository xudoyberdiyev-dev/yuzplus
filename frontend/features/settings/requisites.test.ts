import { describe, expect, it } from "vitest";
import { mainBank, requisiteGaps } from "./requisites";

const full = {
  legalName: "«Farm» MChJ",
  tin: "301234567",
  address: "Toshkent",
  directorName: "A. Karimov",
  accountantName: "B. Aliyeva",
  bankAccounts: [
    { bankName: "Bank A", mfo: "00001", account: "20208000100000000001", main: false },
    { bankName: "Bank B", mfo: "00002", account: "20208000100000000002", main: true },
  ],
};

describe("requisiteGaps", () => {
  it("toʻliq rekvizitlarda boʻsh joy yoʻq", () => {
    expect(requisiteGaps(full)).toEqual([]);
  });
  it("yetishmayotgan maydonlarni tartib bilan qaytaradi", () => {
    expect(requisiteGaps({ ...full, address: " ", bankAccounts: [], accountantName: undefined })).toEqual([
      "address",
      "bank",
      "accountant",
    ]);
  });
});

describe("mainBank", () => {
  it("asosiy hisobni tanlaydi", () => {
    expect(mainBank(full)?.bankName).toBe("Bank B");
  });
  it("asosiy belgilanmagan boʻlsa — birinchisi; boʻsh — null", () => {
    expect(mainBank({ bankAccounts: [{ ...full.bankAccounts[0]!, main: false }] })?.bankName).toBe("Bank A");
    expect(mainBank({ bankAccounts: [] })).toBeNull();
  });
});
