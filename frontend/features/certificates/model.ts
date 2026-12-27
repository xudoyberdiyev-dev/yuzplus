import { parseUzDate } from "@/features/counterparties/api";
import type { components } from "@/lib/api/schema";
import { formatDate } from "@/lib/format";

export type CertRow = components["schemas"]["CertificateRow"];
export type CertInfo = components["schemas"]["CertificateInfo"];
export type CertTab = "ALL" | CertRow["status"];

/** Namunadagi tartib: Hammasi, yoʻq, yaqin, oʻtgan, bor. */
export const CERT_TABS: CertTab[] = ["ALL", "NONE", "EXPIRING", "EXPIRED", "OK"];
const SIZES = [25, 50, 100] as const;
/** «Yetkazib beruvchisiz» (boshlangʻich qoldiq) — server shartnomasi: `supplierId=0`. */
export const NO_SUPPLIER = 0;

export interface CertFilters {
  tab: CertTab;
  q: string;
  /** Standart — faqat omborda bor partiyalar. */
  inStock: boolean;
  warehouseId: number | null;
  supplierId: number | null;
  page: number;
  size: (typeof SIZES)[number];
}

const id = (v: string | null, min: number) => {
  if (v === null || !/^\d+$/.test(v)) return null;
  const n = Number(v);
  return Number.isSafeInteger(n) && n >= min ? n : null;
};

export function parseFilters(p: URLSearchParams): CertFilters {
  return {
    tab: CERT_TABS.find((x) => x === p.get("tab")) ?? "ALL",
    q: (p.get("q") ?? "").trim(),
    inStock: p.get("stock") !== "all",
    warehouseId: id(p.get("wh"), 1),
    supplierId: id(p.get("sup"), NO_SUPPLIER),
    page: id(p.get("page"), 1) ?? 1,
    size: SIZES.find((s) => String(s) === p.get("size")) ?? 25,
  };
}

export function serializeFilters(f: CertFilters): string {
  const p = new URLSearchParams();
  if (f.tab !== "ALL") p.set("tab", f.tab);
  if (f.q) p.set("q", f.q);
  if (!f.inStock) p.set("stock", "all");
  if (f.warehouseId !== null) p.set("wh", String(f.warehouseId));
  if (f.supplierId !== null) p.set("sup", String(f.supplierId));
  if (f.page > 1) p.set("page", String(f.page));
  if (f.size !== 25) p.set("size", String(f.size));
  return p.toString();
}

export const isFiltered = (f: CertFilters) => Boolean(f.q) || !f.inStock || f.warehouseId !== null || f.supplierId !== null;

export const dayText = (iso: string) => formatDate(new Date(`${iso}T00:00:00+05:00`));

export const fileHref = (certificateId: number, download = false) =>
  `/api/certificates/${certificateId}/file${download ? "?download=true" : ""}`;

/** 1 258 291 → «1,2 MB»; 1 MB dan kichigi — KB (faqat koʻrsatish uchun). */
export function sizeText(bytes: number): string {
  const mb = 1024 * 1024;
  if (bytes < mb) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / mb).toFixed(1).replace(".", ",")} MB`;
}

export const CERT_ACCEPT = ".pdf,.jpg,.jpeg,.png,application/pdf,image/jpeg,image/png";
export const CERT_MAX_BYTES = 10 * 1024 * 1024;
export const CERT_MAX_BATCHES = 50;
const TYPES = ["application/pdf", "image/jpeg", "image/png"];

/** Yuborishdan oldingi tekshiruv; server turini mazmuni boʻyicha baribir oʻzi tekshiradi. */
export function fileProblem(file: { name: string; type: string; size: number }): "fileType" | "fileSize" | null {
  const typeOk = file.type ? TYPES.includes(file.type) : /\.(pdf|jpe?g|png)$/i.test(file.name);
  if (!typeOk) return "fileType";
  return file.size <= 0 || file.size > CERT_MAX_BYTES ? "fileSize" : null;
}

export interface CertForm {
  productId: string | null;
  batchIds: string[];
  number: string;
  issuer: string;
  issued: string;
  valid: string;
  file: File | null;
}

export type CertField = "product" | "batches" | "number" | "issuer" | "issued" | "valid" | "file";
export type CertProblem =
  "product" | "batches" | "tooMany" | "required" | "date" | "future" | "order" | "fileRequired" | "fileType" | "fileSize";

/** Shakl xatolari (`today` — Toshkent sanasi, YYYY-MM-DD). Boʻsh obyekt — yuborish mumkin. */
export function formProblems(f: CertForm, today: string): Partial<Record<CertField, CertProblem>> {
  const e: Partial<Record<CertField, CertProblem>> = {};
  if (!f.productId) e.product = "product";
  if (f.batchIds.length === 0) e.batches = "batches";
  else if (f.batchIds.length > CERT_MAX_BATCHES) e.batches = "tooMany";
  if (!f.number.trim()) e.number = "required";
  if (!f.issuer.trim()) e.issuer = "required";
  const issued = parseUzDate(f.issued);
  const valid = parseUzDate(f.valid);
  if (!issued) e.issued = issued === null ? "date" : "required";
  else if (issued > today) e.issued = "future";
  if (!valid) e.valid = valid === null ? "date" : "required";
  else if (issued && valid < issued) e.valid = "order";
  if (!f.file) e.file = "fileRequired";
  else {
    const p = fileProblem(f.file);
    if (p) e.file = p;
  }
  return e;
}

/** `multipart/form-data` tanasi (faqat xatosiz shakl uchun). */
export function toFormData(f: CertForm): FormData {
  const fd = new FormData();
  fd.append("productId", f.productId ?? "");
  for (const b of f.batchIds) fd.append("batchId", b);
  fd.append("number", f.number.trim());
  fd.append("issuer", f.issuer.trim());
  fd.append("issuedOn", parseUzDate(f.issued) ?? "");
  fd.append("validUntil", parseUzDate(f.valid) ?? "");
  if (f.file) fd.append("file", f.file);
  return fd;
}
