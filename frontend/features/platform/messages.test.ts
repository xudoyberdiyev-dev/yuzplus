import { describe, expect, it } from "vitest";
import uz from "@/messages/uz-Latn/platform.json";
import ru from "@/messages/ru/platform.json";
import {
  MESSAGE_CHANNELS,
  TEMPLATE_GROUPS,
  autoCyrl,
  buttonFinalUrl,
  draftErrors,
  draftOf,
  insertAt,
  missingPaymentLink,
  renderSample,
  smsParts,
  unknownVariables,
  updateOf,
  type MessageTemplateDetail,
} from "./messages";

const SAMPLE = {
  kompaniya_nomi: "Shifo-Nur Farm Distribyutsiya",
  summa: "1\u00a0200\u00a0000,00",
  toxtatish_sanasi: "27.11.2026",
  tolov_havolasi: "100plus.uz/pay/0412",
};
const VARS = Object.keys(SAMPLE);
const SMS = "{kompaniya_nomi}: qarz {summa} soʻm. {toxtatish_sanasi} kuni ERP toʻxtatiladi. Hoziroq toʻlang: {tolov_havolasi}.";

const detail: MessageTemplateDetail = {
  code: "SUSPEND_WARNING",
  group: "BILLING",
  version: 3,
  variables: VARS,
  payment: true,
  sample: SAMPLE,
  buttonHosts: ["100plus.uz", "*.100plus.uz"],
  buttonVariables: ["tolov_havolasi"],
  texts: [
    {
      channel: "SMS",
      enabled: true,
      custom: false,
      bodyLatn: SMS,
      bodyCyrl: "авто",
      bodyRu: "{kompaniya_nomi}: долг {summa} сум.",
      subjectCyrlAuto: true,
      bodyCyrlAuto: true,
    },
    {
      channel: "EMAIL",
      enabled: false,
      custom: true,
      subjectLatn: "Qarz",
      subjectCyrl: "Қарз",
      subjectRu: "Долг",
      bodyLatn: "{summa}",
      bodyCyrl: "{summa} сўм",
      bodyRu: "{summa}",
      subjectCyrlAuto: false,
      bodyCyrlAuto: false,
    },
  ],
};

describe("SA4 shablon matni", () => {
  it("Email: mavzu kirilchasi qoʻlda, matniniki avtomatik — matn kirilchasi yuborilmaydi (lotinchadan qayta olinadi)", () => {
    const email = detail.texts.find((x) => x.channel === "EMAIL")!;
    const mixed: MessageTemplateDetail = {
      ...detail,
      texts: [{ ...email, subjectCyrl: "Қарз (қўлда)", subjectCyrlAuto: false, bodyCyrl: "{summa} эски", bodyCyrlAuto: true }],
    };
    const d = draftOf(mixed);
    expect(d.EMAIL!.subjectCyrl).toBe("Қарз (қўлда)");
    expect(d.EMAIL!.bodyCyrl).toBeNull();
    const [u] = updateOf({ EMAIL: { ...d.EMAIL!, bodyLatn: "{summa} yangi" } });
    expect(u).toMatchObject({ channel: "EMAIL", subjectCyrl: "Қарз (қўлда)", bodyLatn: "{summa} yangi" });
    expect(u!.bodyCyrl).toBeUndefined();
  });

  it("oʻzgaruvchilar: nomaʼlumi tartib bilan, takrorsiz", () => {
    expect(unknownVariables("{kompaniya_nomi} {sumaa} {sumaa} {x}", VARS)).toEqual(["sumaa", "x"]);
    expect(unknownVariables("{Summa} { summa } {}", VARS)).toEqual([]);
  });

  it("namuna: dizayndagi 126 belgi · 2 ta SMS", () => {
    const out = renderSample(SMS, SAMPLE);
    expect(out).toBe(
      "Shifo-Nur Farm Distribyutsiya: qarz 1\u00a0200\u00a0000,00 soʻm. 27.11.2026 kuni ERP toʻxtatiladi. Hoziroq toʻlang: 100plus.uz/pay/0412.",
    );
    expect([...out].length).toBe(126);
    expect(smsParts(out)).toBe(2);
    expect(renderSample("{nomalum}", SAMPLE)).toBe("{nomalum}");
    expect(smsParts("")).toBe(0);
    expect(smsParts("a".repeat(70))).toBe(1);
    expect(smsParts("a".repeat(135))).toBe(3);
  });

  it("kirill: oʻzgaruvchi, qisqartma va havola lotincha qoladi", () => {
    expect(autoCyrl("{kompaniya_nomi}: qarz {summa} soʻm. ERP toʻxtatiladi")).toBe("{kompaniya_nomi}: қарз {summa} сўм. ERP тўхтатилади");
    expect(autoCyrl("Kirish: 100plus.uz/i/7Kq2")).toBe("Кириш: 100plus.uz/i/7Kq2");
    expect(autoCyrl("qavs { yolgʻiz")).toBe("қавс { ёлғиз");
  });

  it("toʻlov havolasi yoʻq — ogohlantirish faqat toʻlov shablonida", () => {
    expect(missingPaymentLink(true, "{summa}")).toBe(true);
    expect(missingPaymentLink(true, "{tolov_havolasi}")).toBe(false);
    expect(missingPaymentLink(false, "{summa}")).toBe(false);
    expect(missingPaymentLink(true, " ")).toBe(false);
  });

  it("tahrir: avtomatik kirill null, xatolar va soʻrov", () => {
    const d = draftOf(detail);
    expect(d.SMS!.bodyCyrl).toBeNull();
    expect(d.EMAIL!.bodyCyrl).toBe("{summa} сўм");
    expect(draftErrors(d, VARS, SAMPLE)).toEqual([]);

    const bad = { ...d, SMS: { ...d.SMS!, bodyLatn: "{sumaa}", bodyRu: " " } };
    expect(draftErrors(bad, VARS, SAMPLE)).toEqual([
      { kind: "unknownVariable", channel: "SMS", lang: "latn", field: "body", variable: "sumaa" },
      { kind: "required", channel: "SMS", lang: "ru", field: "body" },
    ]);
    const off = { ...d, SMS: { ...d.SMS!, enabled: false } };
    expect(draftErrors(off, VARS, SAMPLE)).toEqual([{ kind: "noChannel" }]);
    const noSubject = { ...d, EMAIL: { ...d.EMAIL!, subjectRu: "" } };
    expect(draftErrors(noSubject, VARS, SAMPLE)).toEqual([{ kind: "required", channel: "EMAIL", lang: "ru", field: "subject" }]);
    const long = { ...d, SMS: { ...d.SMS!, bodyLatn: "a".repeat(700) } };
    expect(draftErrors(long, VARS, SAMPLE)).toEqual([{ kind: "smsTooLong", channel: "SMS", lang: "latn", field: "body" }]);

    const body = updateOf(d);
    expect(body.map((x) => x.channel)).toEqual(["EMAIL", "SMS"]);
    expect(body[0]).toMatchObject({ subjectLatn: "Qarz", subjectRu: "Долг", subjectCyrl: "Қарз", bodyCyrl: "{summa} сўм" });
    expect(body[1]).toMatchObject({ enabled: true, bodyCyrl: undefined, subjectLatn: undefined });
  });

  it("oʻzgaruvchini kursor joyiga qoʻshish", () => {
    expect(insertAt("ab", 1, 1, "{x}")).toEqual({ text: "a{x}b", caret: 4 });
    expect(insertAt("abc", 0, 3, "{x}")).toEqual({ text: "{x}", caret: 3 });
    expect(insertAt("ab", 9, 9, "{x}")).toEqual({ text: "ab{x}", caret: 5 });
  });

  it("i18n: har shablon, guruh va kanal kalitlari ikkala tilda", () => {
    const codes = [
      "INVOICE_ISSUED",
      "PAYMENT_REMINDER",
      "PAYMENT_OVERDUE",
      "SUSPEND_WARNING",
      "COMPANY_SUSPENDED",
      "TRIAL_ENDING",
      "TARIFF_CHANGE",
      "COMPANY_ADMIN_INVITE",
      "STAFF_INVITE",
      "MAINTENANCE",
      "DOC_VERSION",
    ];
    const keys = [
      ...codes.flatMap((c) => [`tpl_${c}_t`, `tpl_${c}_d`, `tpl_${c}_w`]),
      ...TEMPLATE_GROUPS.map((g) => `grp${g}`),
      ...MESSAGE_CHANNELS.flatMap((c) => [`ch${c}`, `tplNotReady${c}`]),
      ...["READY", "NOT_CONFIGURED", "NOT_CONNECTED"].map((s) => `chState${s}`),
    ];
    for (const k of keys) {
      expect(uz, k).toHaveProperty([k]);
      expect(ru, k).toHaveProperty([k]);
    }
  });
});

describe("SA4-2 sinov natijasi va jurnal holati", () => {
  it("natija → xabar kaliti va rang; har sabab uchun matn bor (uz, ru)", async () => {
    const { testResultMessage, sendStatusTone, LANG_LOCALE } = await import("./messages");
    expect(testResultMessage({ status: "SENT" })).toEqual({ key: "tplTest_SENT", tone: "success" });
    expect(testResultMessage({ status: "SKIPPED", reason: "NOT_LINKED" })).toEqual({ key: "tplTest_NOT_LINKED", tone: "warning" });
    expect(testResultMessage({ status: "FAILED", reason: "SEND_ERROR" })).toEqual({ key: "tplTest_SEND_ERROR", tone: "danger" });
    expect(testResultMessage({ status: "FAILED" })).toEqual({ key: "tplTest_SEND_ERROR", tone: "danger" });
    for (const reason of ["NOT_CONNECTED", "NOT_CONFIGURED", "NOT_LINKED", "NO_RECIPIENT", "SEND_ERROR"] as const) {
      expect(uz).toHaveProperty(`tplTest_${reason}`);
      expect(ru).toHaveProperty(`tplTest_${reason}`);
      expect(uz).toHaveProperty(`logReason_${reason}`);
      expect(ru).toHaveProperty(`logReason_${reason}`);
    }
    expect(sendStatusTone("SENT")).toBe("success");
    expect(sendStatusTone("FAILED")).toBe("danger");
    expect(sendStatusTone("SKIPPED")).toBe("neutral");
    expect(LANG_LOCALE).toEqual({ latn: "uz-Latn", cyrl: "uz-Cyrl", ru: "ru" });
  });
});

describe("buttonFinalUrl", () => {
  const sample = { tolov_havolasi: "100plus.uz/pay/0412", kompaniya_nomi: "Shifo-Nur", kirish_havolasi: "100plus.uz/i/1" };
  it("yakuniy havola — namuna qiymati bilan, sxemasiz boʻlsa https://", () => {
    expect(buttonFinalUrl("{tolov_havolasi}", sample)).toBe("https://100plus.uz/pay/0412");
    expect(buttonFinalUrl("{tolov_havolasi}?a=1", sample)).toBe("https://100plus.uz/pay/0412?a=1");
    expect(buttonFinalUrl("{tolov_havolasi}#b", sample)).toBe("https://100plus.uz/pay/0412#b");
    expect(buttonFinalUrl(" https://100plus.uz/tarif ", sample)).toBe("https://100plus.uz/tarif");
    expect(buttonFinalUrl("https://app.100plus.uz/x", sample)).toBe("https://app.100plus.uz/x");
  });
  it("faqat ruxsat etilgan oʻzgaruvchi va faqat boshida; https, ruxsat etilgan ASCII xost, boʻsh joysiz", () => {
    for (const bad of [
      "http://a.uz",
      "javascript:alert(1)",
      "100plus.uz",
      "https://a.uz/ b",
      "{kompaniya_nomi}",
      "https://a.uz/{tolov_havolasi}",
      "x{tolov_havolasi}",
      "{nomalum_havolasi}",
      "{kirish_havolasi}",
      "https://",
      "https://foydalanuvchi@100plus.uz",
      "{tolov_havolasi}.boshqa.uz/x",
      "{tolov_havolasi}:8443@boshqa.uz",
      "{tolov_havolasi}-x.uz",
      "https://a.uz",
      "https://100plus.uz.boshqa.uz/pay",
      "https://boshqa100plus.uz",
      "https://100рlus.uz",
      "https://bücher.100plus.uz",
      "https://100plus.uz\\@boshqa.uz",
    ]) {
      expect(buttonFinalUrl(bad, sample), bad).toBeNull();
    }
    for (const value of [
      "javascript:alert(1)",
      "http://a.uz",
      "https://a b.uz",
      "https://u:p@100plus.uz",
      "",
      "HTTPS://100plus.uz",
      "boshqa.uz",
    ]) {
      expect(buttonFinalUrl("{tolov_havolasi}", { tolov_havolasi: value }), value).toBeNull();
    }
  });
  it("dastur manzili xosti — shablon tafsilotidagi roʻyxatdan", () => {
    const rules = { hosts: ["100plus.uz", "*.100plus.uz", "erp.mijoz.uz"], variables: ["tolov_havolasi"] };
    expect(buttonFinalUrl("https://erp.mijoz.uz/pay", sample, rules)).toBe("https://erp.mijoz.uz/pay");
    expect(buttonFinalUrl("https://erp.mijoz.uz/pay", sample)).toBeNull();
    expect(buttonFinalUrl("https://sub.erp.mijoz.uz/pay", sample, rules)).toBeNull();
    expect(buttonFinalUrl("{tolov_havolasi}", sample, { ...rules, variables: [] })).toBeNull();
  });
});
