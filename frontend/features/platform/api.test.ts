import { describe, expect, it } from "vitest";
import { MESSAGES } from "@/i18n/messages";
import { ApiError } from "@/lib/api/client";
import { INDUSTRY_TEMPLATES, industryTemplate } from "./industry";
import {
  INDUSTRIES,
  MODULE_KEYS,
  auditActionKey,
  isKnownModule,
  credentialsOutcome,
  isAuditWarning,
  isValidTin,
  normalizeCode,
} from "./api";

describe("platform", () => {
  it("kod — faqat raqamlar, koʻpi bilan 6 ta (joylashtirilgan matndan ham)", () => {
    expect(normalizeCode("482 917")).toBe("482917");
    expect(normalizeCode("12-34-56-78")).toBe("123456");
    expect(normalizeCode("abc")).toBe("");
  });

  it("kirish: kodsiz soʻrov natijasiga qarab keyingi qadam", () => {
    expect(credentialsOutcome({ status: "SETUP", otpauthUri: "otpauth://totp/x", secret: "ABC" })).toBe("setup");
    expect(credentialsOutcome({ status: "SETUP" })).toBe("error");
    expect(credentialsOutcome({ status: "OK" })).toBe("done");
    expect(credentialsOutcome(undefined, new ApiError(401, { code: "platform.codeWrong" }))).toBe("otp");
    expect(credentialsOutcome(undefined, new ApiError(401, { code: "auth.badCredentials" }))).toBe("error");
    expect(credentialsOutcome(undefined, new ApiError(409, { code: "platform.keyMissing" }))).toBe("error");
    expect(credentialsOutcome(undefined, new Error("tarmoq"))).toBe("error");
  });

  it("STIR — boʻsh yoki 9 ta raqam", () => {
    expect(isValidTin("")).toBe(true);
    expect(isValidTin("305482917")).toBe(true);
    expect(isValidTin("30548291")).toBe(false);
    expect(isValidTin("30548291a")).toBe(false);
  });

  it("har soha uch tilda nomlangan", () => {
    for (const locale of ["uz-Latn", "uz-Cyrl", "ru"] as const) {
      const platform = MESSAGES[locale].platform as Record<string, string>;
      for (const i of INDUSTRIES) expect(platform[`industry${i}`], `${locale} ${i}`).toBeTruthy();
    }
  });

  it("audit amallari — maʼlumlari tarjima kaliti bilan, nomaʼlumi xom nomda; uch tilda kalit bor", () => {
    for (const a of [
      "platform.login",
      "platform.loginCodeWrong",
      "platform.totpEnrolled",
      "platform.companyCreate",
      "platform.companyStatus",
      "platform.companyModule",
    ]) {
      const key = auditActionKey(a);
      expect(key).not.toBeNull();
      for (const locale of Object.keys(MESSAGES) as (keyof typeof MESSAGES)[]) {
        expect((MESSAGES[locale].platform as Record<string, string>)[key as string]).toBeTruthy();
      }
    }
    expect(auditActionKey("platform.yangiAmal")).toBeNull();
    expect(auditActionKey("toString")).toBeNull();
    expect(isAuditWarning("platform.loginCodeWrong")).toBe(true);
    expect(isAuditWarning("platform.login")).toBe(false);
  });
});

describe("KS1 modullar", () => {
  it("har modulning nomi va izohi uch tilda bor; nomaʼlum kalit — yoʻq", () => {
    for (const k of MODULE_KEYS) {
      expect(isKnownModule(k)).toBe(true);
      for (const locale of Object.keys(MESSAGES) as (keyof typeof MESSAGES)[]) {
        const m = MESSAGES[locale].platform as Record<string, string>;
        expect(m[`m_${k}`]).toBeTruthy();
        expect(m[`m_${k}_d`]).toBeTruthy();
      }
    }
    expect(isKnownModule("new_features")).toBe(false);
  });
});

describe("KS2 soha shablonlari", () => {
  it("har soha uchun shablon bor; tayyorlari — farmatsevtika, oziq-ovqat, xoʻjalik mollari", () => {
    for (const i of INDUSTRIES) expect(INDUSTRY_TEMPLATES[i]).toBeDefined();
    expect(INDUSTRIES.filter((i) => industryTemplate(i).ready)).toEqual(["PHARMA", "FMCG", "HOUSEHOLD"]);
    expect(industryTemplate("PHARMA").modules).toContain("mod_pharma");
    expect(industryTemplate("FMCG").modules).not.toContain("mod_pharma");
    expect(industryTemplate("NOMALUM")).toEqual({ ready: false, modules: [] });
  });
});
