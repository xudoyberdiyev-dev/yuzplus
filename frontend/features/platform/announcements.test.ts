import { describe, expect, it } from "vitest";
import {
  announcementActions,
  announcementPeriod,
  isoToTashkentLocal,
  tashkentLocalToIso,
  toNewAnnouncement,
  validateAnnouncement,
  type AnnouncementForm,
} from "./announcements";

const NOW = new Date("2026-12-26T06:00:00Z"); // Toshkent 11:00

const form = (over: Partial<AnnouncementForm> = {}): AnnouncementForm => ({
  tone: "INFO",
  dismissible: true,
  audience: "ALL",
  companyIds: [],
  titleLatn: "Yangi hisob-faktura shakli",
  bodyLatn: "1-yanvardan yangi shakl.",
  titleRu: "",
  bodyRu: "",
  startNow: true,
  startsAt: "",
  endsAt: "2027-01-05T18:00",
  ...over,
});

describe("SA6-4 eʼlonlar: vaqt (Toshkent)", () => {
  it("datetime-local ↔ ISO — Toshkent UTC+5", () => {
    expect(tashkentLocalToIso("2026-12-01T09:00")).toBe("2026-12-01T04:00:00.000Z");
    expect(isoToTashkentLocal("2026-12-01T04:00:00.000Z")).toBe("2026-12-01T09:00");
    expect(tashkentLocalToIso("01.12.2026 09:00")).toBeNull();
    expect(tashkentLocalToIso("")).toBeNull();
  });

  it("koʻrinish davri: qisqa format, qoralama — «—»", () => {
    expect(announcementPeriod({ status: "PLANNED", startsAt: "2026-11-27T21:00:00Z", endsAt: "2026-11-28T23:00:00Z" })).toBe(
      "28.11 02:00 – 29.11 04:00",
    );
    expect(announcementPeriod({ status: "DRAFT", startsAt: undefined, endsAt: "2026-11-28T23:00:00Z" })).toBe("—");
  });
});

describe("SA6-4 eʼlonlar: forma", () => {
  it("toʻgʻri forma — xatosiz", () => {
    expect(validateAnnouncement(form(), NOW)).toEqual([]);
  });

  it("oʻzbekcha majburiy, ruscha — juft, tanlangan — kamida bitta kompaniya", () => {
    expect(validateAnnouncement(form({ titleLatn: "  " }), NOW)).toContain("textRequired");
    expect(validateAnnouncement(form({ titleRu: "Заголовок" }), NOW)).toContain("ruPair");
    expect(validateAnnouncement(form({ audience: "SELECTED" }), NOW)).toContain("companies");
    expect(validateAnnouncement(form({ audience: "SELECTED", companyIds: [7] }), NOW)).toEqual([]);
  });

  it("davr: tugash boshlanishdan va hozirdan keyin", () => {
    expect(validateAnnouncement(form({ endsAt: "2026-12-26T10:00" }), NOW)).toContain("period");
    expect(validateAnnouncement(form({ startNow: false, startsAt: "2027-01-10T09:00" }), NOW)).toContain("period");
    expect(validateAnnouncement(form({ startNow: false, startsAt: "" }), NOW)).toContain("startsAt");
    expect(validateAnnouncement(form({ endsAt: "" }), NOW)).toContain("endsAt");
  });

  it("soʻrov: ruscha boʻsh — yuborilmaydi, «Barcha» — kompaniyalarsiz, «Darhol» — boshlanishsiz", () => {
    const body = toNewAnnouncement(form({ companyIds: [3], titleLatn: " <b>Sarlavha</b> " }), true);
    expect(body).toMatchObject({ titleLatn: "<b>Sarlavha</b>", companyIds: [], draft: true, endsAt: "2027-01-05T13:00:00.000Z" });
    expect(body.titleRu).toBeUndefined();
    expect(body.startsAt).toBeUndefined();
    const ru = toNewAnnouncement(
      form({ titleRu: "Заголовок", bodyRu: "Текст", startNow: false, startsAt: "2027-01-01T09:00", audience: "SELECTED", companyIds: [3] }),
      false,
    );
    expect(ru).toMatchObject({ titleRu: "Заголовок", bodyRu: "Текст", startsAt: "2027-01-01T04:00:00.000Z", companyIds: [3] });
  });

  it("amallar holat boʻyicha", () => {
    expect(announcementActions("DRAFT")).toEqual(["publish", "delete"]);
    expect(announcementActions("ACTIVE")).toEqual(["end", "delete"]);
    expect(announcementActions("PLANNED")).toEqual(["end", "delete"]);
    expect(announcementActions("ENDED")).toEqual(["delete"]);
  });
});
