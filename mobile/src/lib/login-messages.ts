import type { MessageKey } from "../i18n";
import type { LoginErrorKind } from "./auth";
import type { PasswordProblem } from "./password-rules";

// Kirish ekrani xabarlari — eski (V1) va v2 (HV-8) koʻrinish uchun umumiy.
export const LOGIN_ERROR = {
  credentials: "login.failed",
  locked: "login.locked",
  role: "login.notDriver",
  passwordChange: "login.passwordChange",
  blocked: "login.blocked",
  maintenance: "login.maintenance",
  network: "login.network",
} as const satisfies Record<LoginErrorKind, MessageKey>;

export const PASSWORD_PROBLEM = {
  short: "login.pwShort",
  chars: "login.pwChars",
  same: "login.pwSame",
  mismatch: "login.pwMismatch",
} as const satisfies Record<PasswordProblem, MessageKey>;
