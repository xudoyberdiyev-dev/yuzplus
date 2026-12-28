import { describe, expect, it } from "vitest";
import { MESSAGES } from "@/i18n/messages";
import { auditActionKey } from "./api";
import { changePasswordError } from "./change-password";

describe("super admin oʻz parolini almashtirish", () => {
  const ok = { current: "Eski-parol-2026", next: "Yangi-parol-2027", repeat: "Yangi-parol-2027", code: "123456" };

  it("forma xatolari: qisqa parol, mos emas, kod 6 raqam emas", () => {
    expect(changePasswordError(ok)).toBeNull();
    expect(changePasswordError({ ...ok, next: "Qisqa-1", repeat: "Qisqa-1" })).toBe("pwShort");
    expect(changePasswordError({ ...ok, repeat: "Boshqa-parol-2027" })).toBe("pwMismatch");
    expect(changePasswordError({ ...ok, code: "12345" })).toBe("codeInvalid");
  });

  it("audit amallari va matnlar uch tilda", () => {
    expect(auditActionKey("platform.passwordChange")).toBe("auditPasswordChange");
    expect(auditActionKey("platform.passwordChangeDenied")).toBe("auditPasswordChangeDenied");
    for (const m of Object.values(MESSAGES)) {
      const p = (m as { platform: Record<string, string> }).platform;
      for (const k of [
        "changePassword",
        "currentPassword",
        "changePasswordText",
        "passwordChanged",
        "auditPasswordChange",
        "currentPasswordRequired",
        "passwordChangeFailed",
      ]) {
        expect(p[k], k).toBeTruthy();
      }
    }
  });
});
