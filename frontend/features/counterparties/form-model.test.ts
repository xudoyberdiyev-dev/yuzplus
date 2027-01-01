import { afterEach, describe, expect, it, vi } from "vitest";
import { emptyForm, licenseRequests, termsRequest, toRequest, validateForm, type CpForm } from "./form-model";

const base = (p: Partial<CpForm> = {}): CpForm => ({
  ...emptyForm("3"),
  tin: "302 118 447",
  name: "Shifo",
  kind: "PHARMACY",
  pharmNo: "FA-1",
  pharmUntil: "04.10.2030",
  ...p,
});
const NEW_C = { isNew: true, supplier: false, terms: true };

describe("counterparty form-model", () => {
  it("majburiy maydonlar va formatlar", () => {
    expect(validateForm(emptyForm(null), NEW_C)).toMatchObject({
      tin: "required",
      name: "required",
      kind: "required",
      branchId: "required",
    });
    expect(validateForm(base(), NEW_C)).toEqual({});
    expect(validateForm(base({ tin: "12345" }), NEW_C).tin).toBe("tin");
    expect(validateForm(base({ tin: "12345678901234" }), NEW_C).tin).toBeUndefined();
    expect(validateForm(base({ email: "x@" }), NEW_C).email).toBe("email");
    expect(validateForm(base({ bankMfo: "123" }), NEW_C).bankMfo).toBe("mfo");
    expect(validateForm(base({ bankAccount: "2020 8000 9001 0020 0300" }), NEW_C).bankAccount).toBeUndefined();
    expect(validateForm(base({ limit: "abc" }), NEW_C).limit).toBe("money");
    expect(validateForm(base({ days: "400" }), NEW_C).days).toBe("days");
  });

  it("kontakt: ism boʻlmasa — xato, boʻsh qator — eʼtiborsiz", () => {
    const f = base({
      contacts: [
        { name: "", position: "", phone: "" },
        { name: "", position: "Mudir", phone: "" },
      ],
    });
    expect(validateForm(f, NEW_C)).toEqual({ contact1: "contactName" });
  });

  it("litsenziya: yangi kontragentda majburiy (E9); nazoratdagi — yoqilsa majburiy", () => {
    expect(validateForm(base({ pharmNo: "", pharmUntil: "" }), NEW_C)).toEqual({ pharmNo: "required", pharmUntil: "required" });
    expect(validateForm(base({ pharmUntil: "" }), NEW_C).pharmUntil).toBe("required");
    expect(validateForm(base({ pharmNo: "FA-1", pharmUntil: "31.02.2030" }), NEW_C).pharmUntil).toBe("date");
    expect(validateForm(base({ pharmNo: "FA-1", pharmUntil: "01.01.2020" }), NEW_C).pharmUntil).toBe("dateOrder");
    expect(validateForm(base({ ctrl: true }), NEW_C)).toMatchObject({ ctrlNo: "required", ctrlUntil: "required" });
    // Tahrirda litsenziya va shartlar tekshirilmaydi
    expect(validateForm(base({ ctrl: true, branchId: null }), { isNew: false, supplier: false, terms: true })).toEqual({});
  });

  it("YB: asosiy toʻlov turi majburiy, limit yoʻq", () => {
    const o = { isNew: true, supplier: true, terms: true };
    expect(validateForm(base({ limit: "x" }), o)).toEqual({ mainPay: "required" });
    expect(termsRequest(base({ mainPay: "CASH", days: "45" }), true)).toEqual({ supplierPaymentDays: 45, defaultPaymentType: "CASH" });
    expect(termsRequest(base({ mainPay: "CASH", days: "45", lead: "3" }), true)).toMatchObject({ supplierDeliveryDays: 3 });
    expect(validateForm(base({ mainPay: "CASH", lead: "400" }), o)).toEqual({ lead: "days" });
  });

  it("soʻrov: STIR boʻshliqsiz, kontaktlar toʻldirilganlari, birinchisi — masʼul shaxs", () => {
    const r = toRequest(
      base({
        contacts: [
          { name: " ", position: "", phone: "" },
          { name: "Aliyev", position: "Mudir", phone: "" },
        ],
        bankAccount: "2020 8000",
      }),
      { customer: true, supplier: false },
    );
    expect(r.tin).toBe("302118447");
    expect(r.contacts).toEqual([{ name: "Aliyev", position: "Mudir", phone: undefined }]);
    expect(r.contactPerson).toBe("Aliyev");
    expect(r.bankAccount).toBe("20208000");
    expect(termsRequest(base({ limit: "15.000.000", priceTypeId: "" }), false)).toEqual({
      creditLimit: "15000000",
      paymentDays: 30,
      priceTypeId: undefined,
    });
  });

  it("E8: mijoz standart chegirmasi %", () => {
    const o = { isNew: true, supplier: false, terms: true };
    expect(validateForm(base({ disc: "2,5" }), o)).toEqual({});
    expect(validateForm(base({ disc: "100" }), o)).toEqual({ disc: "pct" });
    expect(termsRequest(base({ disc: "2,5" }), false)).toMatchObject({ discountPct: 2.5 });
  });

  it("litsenziyalar: farmatsevtika va nazoratdagi", () => {
    expect(licenseRequests(base({ pharmNo: "", pharmUntil: "" }))).toEqual([]);
    const l = licenseRequests(base({ pharmNo: "FA-1", pharmUntil: "04.10.2030", ctrl: true, ctrlNo: "NP-2", ctrlUntil: "04.10.2030" }));
    expect(l).toHaveLength(2);
    expect(l[0]).toMatchObject({ number: "FA-1", validUntil: "2030-10-04", controlledAllowed: false });
    expect(l[1]).toMatchObject({ number: "NP-2", controlledAllowed: true });
  });
});

describe("litsenziya muddati — «bugun» Toshkent kuni boʻyicha", () => {
  afterEach(() => vi.useRealTimers());

  it("Toshkent 00:30 (UTC hali kecha): bugungi sana muddat sifatida rad etiladi, ertangisi qabul qilinadi", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-12-31T19:30:00Z")); // Toshkent: 01.01.2027 00:30
    expect(validateForm(base({ pharmNo: "FA-1", pharmUntil: "01.01.2027" }), NEW_C).pharmUntil).toBe("dateOrder");
    expect(validateForm(base({ pharmNo: "FA-1", pharmUntil: "02.01.2027" }), NEW_C).pharmUntil).toBeUndefined();
  });
});
