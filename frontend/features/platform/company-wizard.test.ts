import { describe, expect, it } from "vitest";
import type { TariffRow } from "./api";
import {
  EMPTY_WIZARD,
  duplicateTin,
  monthlyPrice,
  parseTrialDays,
  pharmaWithoutMarking,
  stepOfField,
  toRequest,
  trialEndDate,
  validateStep,
} from "./company-wizard";

const plan = (code: string, price: string | undefined, modules: string[], status: TariffRow["status"] = "ACTIVE"): TariffRow => ({
  id: 1,
  code,
  name: code,
  companies: 0,
  activeCompanies: 0,
  trialCompanies: 0,
  maxBranches: 1,
  maxUsers: 10,
  maxWarehouses: 1,
  modules,
  price,
  status,
});
const tariffs = [
  plan("START", "750000.00", ["mod_batch_expiry"]),
  plan("BUSINESS", "1200000.00", ["mod_batch_expiry", "mod_marking"]),
  plan("OLD", "100000.00", [], "ARCHIVED"),
];
const ctx = { ready: (i: string) => i !== "BUILDING" && i !== "OTHER", tariffs };
const filled = { ...EMPTY_WIZARD, name: " Shifo Farm ", tin: "301234567", directorName: "Aziz Karimov", offer: true };

describe("validateStep (SA2-5)", () => {
  it("1-qadam: nomi majburiy, STIR aniq 9 ta raqam", () => {
    expect(validateStep(0, EMPTY_WIZARD, ctx)).toEqual({ name: "nameRequired", tin: "tinInvalid" });
    expect(validateStep(0, { ...filled, tin: "30123456" }, ctx)).toEqual({ tin: "tinInvalid" });
    expect(validateStep(0, filled, ctx)).toEqual({});
  });
  it("2-qadam: tayyor boʻlmagan soha, arxiv tarif va sinov 14–30 kun", () => {
    expect(validateStep(1, filled, ctx)).toEqual({});
    expect(validateStep(1, { ...filled, industry: "BUILDING" }, ctx)).toEqual({ industry: "industrySoonShort" });
    expect(validateStep(1, { ...filled, tariff: "OLD" }, ctx)).toEqual({ tariff: "wzTariffRequired" });
    expect(validateStep(1, { ...filled, trialDays: "13" }, ctx)).toEqual({ trialDays: "wzTrialRange" });
    expect(validateStep(1, { ...filled, trialDays: "31" }, ctx)).toEqual({ trialDays: "wzTrialRange" });
    expect(validateStep(1, { ...filled, trialDays: "30" }, ctx)).toEqual({});
  });
  it("3-qadam: Direktor ismi majburiy", () => {
    expect(validateStep(2, { ...filled, directorName: "  " }, ctx)).toEqual({ directorName: "directorRequired" });
  });
  it("Xulosa: barcha qadamlar va oferta belgisi", () => {
    expect(validateStep(3, filled, ctx)).toEqual({});
    expect(validateStep(3, { ...filled, offer: false }, ctx)).toEqual({ offer: "wzOfferRequired" });
    const e = validateStep(3, { ...filled, name: "", offer: false }, ctx);
    expect(Object.keys(e)).toEqual(["name", "offer"]);
    expect(stepOfField("name")).toBe(0);
    expect(stepOfField("trialDays")).toBe(1);
    expect(stepOfField("directorName")).toBe(2);
  });
});

describe("sinov, narx va STIR (SA2-5)", () => {
  it("parseTrialDays — faqat 14…30 butun son", () => {
    expect(parseTrialDays("14")).toBe(14);
    expect(parseTrialDays(" 21 ")).toBe(21);
    expect(parseTrialDays("")).toBeNull();
    expect(parseTrialDays("2a")).toBeNull();
    expect(parseTrialDays("100")).toBeNull();
  });
  it("taxminiy oylik narx — tarif narxi satr holida; ruxsatsiz (null) — null", () => {
    expect(monthlyPrice(tariffs, "START")).toBe("750000.00");
    expect(monthlyPrice(tariffs, "BUSINESS")).toBe("1200000.00");
    expect(monthlyPrice([plan("START", undefined, [])], "START")).toBeNull();
    expect(monthlyPrice(undefined, "START")).toBeNull();
  });
  it("sinov tugashi — bugundan N kun keyin", () => {
    const end = trialEndDate(new Date(2026, 11, 22, 10, 0), 14);
    expect([end.getFullYear(), end.getMonth(), end.getDate()]).toEqual([2027, 0, 5]);
  });
  it("farmatsevtika + markirovkasiz tarif — ogohlantirish", () => {
    expect(pharmaWithoutMarking("PHARMA", tariffs[0])).toBe(true);
    expect(pharmaWithoutMarking("PHARMA", tariffs[1])).toBe(false);
    expect(pharmaWithoutMarking("FMCG", tariffs[0])).toBe(false);
    expect(pharmaWithoutMarking("PHARMA", undefined)).toBe(false);
  });
  it("takroriy STIR — mavjud kompaniya nomi", () => {
    const list = [
      { id: 7, name: "Shifo-Nur", tin: "305482917" },
      { id: 8, name: "Yangi", tin: undefined },
    ];
    expect(duplicateTin("305482917", list)).toEqual({ id: 7, name: "Shifo-Nur" });
    expect(duplicateTin("301234567", list)).toBeNull();
    expect(duplicateTin("", list)).toBeNull();
  });
  it("soʻrov — boʻsh joylar olib tashlanadi, sinov son", () => {
    expect(toRequest({ ...filled, trialDays: "21" })).toEqual({
      name: "Shifo Farm",
      tin: "301234567",
      industry: "PHARMA",
      directorName: "Aziz Karimov",
      tariff: "BUSINESS",
      trialDays: 21,
    });
  });
});
