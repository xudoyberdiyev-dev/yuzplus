/** Kodda qatʼiy shablonlar (backend `MessageTemplate` bilan bir xil) — tarjima kalitlari `tpl_<KOD>_t|_d|_w`. */
export const TEMPLATE_CODES = [
  "INVOICE_ISSUED",
  "PAYMENT_REMINDER",
  "PAYMENT_OVERDUE",
  "SUSPEND_WARNING",
  "COMPANY_SUSPENDED",
  "TRIAL_ENDING",
  "TARIFF_CHANGE",
  "COMPANY_ADMIN_INVITE",
  "STAFF_INVITE",
  "SUPPORT_REPLY",
  "SUPPORT_WAITING",
  "SUPPORT_AUTO_RESOLVED",
  "SUPPORT_SLA_BREACH",
  "MAINTENANCE",
  "DOC_VERSION",
] as const;
export type TemplateCode = (typeof TEMPLATE_CODES)[number];

export function isTemplateCode(code: string): code is TemplateCode {
  return (TEMPLATE_CODES as readonly string[]).includes(code);
}
