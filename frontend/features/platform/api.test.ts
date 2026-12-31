import { describe, expect, it } from "vitest";
import { MESSAGES } from "@/i18n/messages";
import { ApiError } from "@/lib/api/client";
import { INDUSTRY_TEMPLATES, industryTemplate } from "./industry";
import {
  INDUSTRIES,
  ROLE_MATRIX,
  absoluteLink,
  hasPlatformPermission,
  auditDetailsText,
  initials,
  staffName,
  isBackupCode,
  normalizeBackupCode,
  MODULE_KEYS,
  auditActionKey,
  isKnownModule,
  credentialsOutcome,
  isAuditWarning,
  AUDIT_DANGER_ACTIONS,
  isValidTin,
  normalizeCode,
  AUDIT_GROUPS,
  AUDIT_GROUP_KEYS,
  EMPTY_AUDIT_FILTER,
  AUDIT_SYSTEM_ACTOR,
  auditQuery,
  auditQuickRange,
  applyAuditQuickFilter,
  auditQuickFilterOf,
  isAuditFilterEmpty,
  isAuditResult,
  splitAuditFields,
  type AuditResult,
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

describe("SA1-4: platforma xodimlari yordamchilari", () => {
  it("bosh harflar", () => {
    expect(initials("Madina Ergasheva")).toBe("ME");
    expect(initials("  dilshod ")).toBe("D");
    expect(initials("Ali Vali Soli")).toBe("AV");
  });

  it("audit: murojaat amallari tarjima qilinadi, `rows` — tanlangan tilda", () => {
    for (const a of AUDIT_GROUPS.companies.filter((x) => x.startsWith("platform.support"))) expect(auditActionKey(a), a).not.toBeNull();
    expect(auditDetailsText("rows: 13", "Yozuvlar")).toBe("Yozuvlar: 13");
    expect(auditDetailsText("q: a, rows: 13", "Yozuvlar")).toBe("q: a, Yozuvlar: 13");
    expect(auditDetailsText("reason: rows: eski", "Yozuvlar")).toBe("reason: rows: eski");
  });

  it("ekrandagi nom: toʻliq ism, boʻlmasa — login", () => {
    expect(staffName({ login: "dilshod", fullName: "Dilshod Karimov" })).toBe("Dilshod Karimov");
    expect(staffName({ login: "dilshod" })).toBe("dilshod");
    expect(staffName({ login: "dilshod", fullName: " " })).toBe("dilshod");
  });

  it("zaxira kod formati", () => {
    expect(normalizeBackupCode("7k2m9qxd")).toBe("7K2M-9QXD");
    expect(normalizeBackupCode("7K2M - 9QXD 12")).toBe("7K2M-9QXD");
    expect(normalizeBackupCode("7k2")).toBe("7K2");
    expect(isBackupCode("7K2M-9QXD")).toBe(true);
    expect(isBackupCode("7K2M-9QX0")).toBe(false); // 0 alifboda yoʻq
    expect(isBackupCode("123456")).toBe(false);
  });

  it("ruxsat va havola", () => {
    expect(hasPlatformPermission({ permissions: ["staff.manage"] }, "staff.manage")).toBe(true);
    expect(hasPlatformPermission({ permissions: ["companies.view"] }, "staff.manage")).toBe(false);
    expect(hasPlatformPermission(undefined, "staff.manage")).toBe(false);
    expect(absoluteLink("/admin/invite/abc", "https://app.100plus.uz/")).toBe("https://app.100plus.uz/admin/invite/abc");
  });

  it("audit: zaxira kod xatosi — ogohlantirish, yangi amallar tarjimada", () => {
    expect(isAuditWarning("platform.loginBackupWrong")).toBe(true);
    expect(auditActionKey("platform.staffBlock")).toBe("auditStaffBlock");
    expect(auditActionKey("platform.passwordReset")).toBe("auditPasswordReset");
  });

  it("rollar matritsasi: Egasi hammasiga ega, xodimlarni faqat Egasi boshqaradi", () => {
    const rows = ROLE_MATRIX.flatMap((g) => g.rows);
    expect(rows.every((r) => r.roles.includes("OWNER"))).toBe(true);
    expect(rows.find((r) => r.key === "staff.manage")?.roles).toEqual(["OWNER"]);
    expect(new Set(rows.map((r) => r.key)).size).toBe(rows.length);
  });

  it("SA6-1: audit filtri → soʻrov; boʻsh qiymatlar yuborilmaydi; harakat turlari uch tilda va takrorlanmaydi", () => {
    expect(auditQuery(EMPTY_AUDIT_FILTER)).toEqual({});
    expect(isAuditFilterEmpty({ ...EMPTY_AUDIT_FILTER, q: "  " })).toBe(true);
    expect(auditQuery({ ...EMPTY_AUDIT_FILTER, q: " Shifo ", group: "tariffs", from: "2026-12-01" })).toEqual({
      q: "Shifo",
      actions: "platform.companyTariff,platform.companyTrial,platform.companyModule",
      from: "2026-12-01",
    });
    const all = AUDIT_GROUP_KEYS.flatMap((g) => [...AUDIT_GROUPS[g]]);
    expect(new Set(all).size).toBe(all.length);
    for (const loc of ["uz-Latn", "uz-Cyrl", "ru"] as const) {
      const m = MESSAGES[loc].platform as Record<string, string>;
      for (const g of AUDIT_GROUP_KEYS) expect(m[`auditGroup_${g}`]).toBeTruthy();
      expect(m.auditIntact).toBeTruthy();
      expect(m.auditChainBrokenText).toContain("{id}");
    }
  });

  it("SA6-2: natija, xodim (0 — tizim) va kompaniya filtri soʻrovga; natijalar tartiblanadi", () => {
    const f = { ...EMPTY_AUDIT_FILTER, results: ["failed", "denied"] as AuditResult[], accountId: AUDIT_SYSTEM_ACTOR, companyId: 7 };
    expect(isAuditFilterEmpty(f)).toBe(false);
    expect(auditQuery(f)).toEqual({ results: "denied,failed", accountId: 0, companyId: 7 });
    expect(isAuditResult("done")).toBe(true);
    expect(isAuditResult("x")).toBe(false);
  });

  it("SA6-2: tezkor filtr tugmasi → soʻrov parametrlari (dizayn QUICK)", () => {
    const base = { ...EMPTY_AUDIT_FILTER, q: "Shifo", companyId: 7, group: "tariffs" as const, results: ["done"] as AuditResult[] };
    const imp = applyAuditQuickFilter(base, "imp");
    expect(auditQuery(imp)).toEqual({ q: "Shifo", companyId: 7, actions: "platform.impersonateStart,platform.impersonateEnd" });
    expect(auditQuickFilterOf(imp)).toBe("imp");
    const danger = applyAuditQuickFilter(base, "danger");
    expect(auditQuery(danger)).toEqual({ q: "Shifo", companyId: 7, actions: AUDIT_DANGER_ACTIONS.join(",") });
    // dizayndagi xavfli yozuvlar: kompaniyani toʻxtatish, avto-toʻxtatish, xodimni bloklash + kirish xavfsizligi
    for (const a of [
      "platform.companyStatus",
      "platform.autoSuspend",
      "platform.staffBlock",
      "platform.loginCodeWrong",
      "platform.loginBackupWrong",
    ]) {
      expect(AUDIT_DANGER_ACTIONS).toContain(a);
    }
    expect(AUDIT_DANGER_ACTIONS).not.toContain("platform.login");
    expect(AUDIT_DANGER_ACTIONS).not.toContain("platform.staffUnblock");
    expect(new Set(AUDIT_DANGER_ACTIONS).size).toBe(AUDIT_DANGER_ACTIONS.length);
    expect(auditQuickFilterOf(danger)).toBe("danger");
    const rej = applyAuditQuickFilter(imp, "rej");
    expect(auditQuery(rej)).toEqual({ q: "Shifo", companyId: 7, results: "denied" });
    expect(auditQuickFilterOf(rej)).toBe("rej");
    const all = applyAuditQuickFilter(rej, "all");
    expect(auditQuery(all)).toEqual({ q: "Shifo", companyId: 7 });
    expect(auditQuickFilterOf(all)).toBe("all");
    expect(isAuditFilterEmpty(applyAuditQuickFilter(EMPTY_AUDIT_FILTER, "danger"))).toBe(false);
    // harakat turi / natija qoʻlda tanlansa — tezkor tugma yoqilmaydi
    expect(auditQuickFilterOf(base)).toBeNull();
    expect(auditQuickFilterOf({ ...EMPTY_AUDIT_FILTER, results: ["denied", "failed"] })).toBeNull();
  });

  it("SA6-2: tezkor davrlar — Toshkent sanasi boʻyicha (UTC 20:00 = Toshkentda ertasi kun)", () => {
    const now = Date.UTC(2026, 11, 25, 20, 0);
    expect(auditQuickRange("today", now)).toEqual(["2026-12-26", "2026-12-26"]);
    expect(auditQuickRange("d7", now)).toEqual(["2026-12-20", "2026-12-26"]);
    expect(auditQuickRange("d30", now)).toEqual(["2026-11-27", "2026-12-26"]);
  });

  it("SA6-2: tafsilot → «Oldin → Keyin», «Sabab» va qolganlari", () => {
    const r = splitAuditFields([
      { key: "account", value: "5" },
      { key: "from", value: "SUPPORT" },
      { key: "reason", value: "ishdan ketgan" },
      { key: "statusFrom", value: "ACTIVE" },
      { key: "statusTo", value: "SUSPENDED" },
      { key: "to", value: "SALES" },
    ]);
    expect(r.diffs).toEqual([
      { field: "", before: "SUPPORT", after: "SALES" },
      { field: "status", before: "ACTIVE", after: "SUSPENDED" },
    ]);
    expect(r.reason).toBe("ishdan ketgan");
    expect(r.rest).toEqual([{ key: "account", value: "5" }]);
    // juftsiz «from» — oddiy kalit
    expect(splitAuditFields([{ key: "from", value: "x" }]).rest).toHaveLength(1);
  });
});
