import { describe, expect, it } from "vitest";
import {
  CERT_MAX_BYTES,
  fileHref,
  fileProblem,
  formProblems,
  isFiltered,
  parseFilters,
  serializeFilters,
  sizeText,
  toFormData,
  type CertForm,
} from "./model";

const parse = (qs: string) => parseFilters(new URLSearchParams(qs));
const pdf = (size = 10) => new File([new Uint8Array(size)], "sert.pdf", { type: "application/pdf" });
const ok = (): CertForm => ({
  productId: "7",
  batchIds: ["11", "12"],
  number: " UZ-24-1 ",
  issuer: "Markaz",
  issued: "10.12.2026",
  valid: "10.12.2028",
  file: pdf(),
});

describe("SERT filtrlari (URL)", () => {
  it("standart: Hammasi, omborda bor, 25 tadan — manzil toza", () => {
    const f = parse("");
    expect(f).toEqual({ tab: "ALL", q: "", inStock: true, warehouseId: null, supplierId: null, page: 1, size: 25 });
    expect(serializeFilters(f)).toBe("");
    expect(isFiltered(f)).toBe(false);
  });

  it("oʻqish va yozish bir-biriga teskari; yetkazib beruvchisiz (0) saqlanadi", () => {
    const qs = "tab=NONE&q=PR-26&stock=all&wh=3&sup=0&page=2&size=50";
    expect(parse(qs).supplierId).toBe(0);
    expect(serializeFilters(parse(qs))).toBe(qs);
    expect(isFiltered(parse(qs))).toBe(true);
  });

  it("buzuq qiymatlar standartga qaytadi", () => {
    expect(parse("tab=X&wh=-1&sup=abc&page=0&size=7&wh=1e9")).toEqual(parse(""));
  });
});

describe("SERT fayli", () => {
  it("faqat PDF, JPG, PNG va 10 MB gacha", () => {
    const f = (name: string, type: string, size = 5) => fileProblem({ name, type, size });
    expect(f("a.pdf", "application/pdf")).toBeNull();
    expect(f("a.jpg", "image/jpeg")).toBeNull();
    expect(f("a.PNG", "")).toBeNull();
    expect(f("a.webp", "image/webp")).toBe("fileType");
    expect(f("a.exe", "")).toBe("fileType");
    expect(f("a.pdf", "application/pdf", CERT_MAX_BYTES)).toBeNull();
    expect(f("a.pdf", "application/pdf", CERT_MAX_BYTES + 1)).toBe("fileSize");
    expect(f("a.pdf", "application/pdf", 0)).toBe("fileSize");
  });

  it("hajm matni va havola", () => {
    expect(sizeText(1_258_291)).toBe("1,2 MB");
    expect(sizeText(20_480)).toBe("20 KB");
    expect(sizeText(1)).toBe("1 KB");
    expect(fileHref(5)).toBe("/api/certificates/5/file");
    expect(fileHref(5, true)).toBe("/api/certificates/5/file?download=true");
  });
});

describe("SERT shakli", () => {
  const today = "2026-12-27";

  it("boʻsh shakl — hamma maydon xatosi", () => {
    const e = formProblems({ productId: null, batchIds: [], number: " ", issuer: "", issued: "", valid: "", file: null }, today);
    expect(e).toEqual({
      product: "product",
      batches: "batches",
      number: "required",
      issuer: "required",
      issued: "required",
      valid: "required",
      file: "fileRequired",
    });
  });

  it("sanalar: notoʻgʻri, kelajakda, teskari; bugun va bir kunlik — mumkin", () => {
    expect(formProblems(ok(), today)).toEqual({});
    expect(formProblems({ ...ok(), issued: "31.02.2026" }, today)).toEqual({ issued: "date" });
    expect(formProblems({ ...ok(), issued: "28.12.2026" }, today)).toEqual({ issued: "future" });
    expect(formProblems({ ...ok(), valid: "09.12.2026" }, today)).toEqual({ valid: "order" });
    expect(formProblems({ ...ok(), issued: "27.12.2026", valid: "27.12.2026" }, today)).toEqual({});
  });

  it("50 tadan ortiq partiya — xato", () => {
    const many = Array.from({ length: 51 }, (_, i) => String(i + 1));
    expect(formProblems({ ...ok(), batchIds: many }, today)).toEqual({ batches: "tooMany" });
    expect(formProblems({ ...ok(), batchIds: many.slice(1) }, today)).toEqual({});
  });

  it("multipart: har partiya alohida `batchId`, sanalar ISO, matn chetlari tozalangan", () => {
    const fd = toFormData(ok());
    expect(fd.get("productId")).toBe("7");
    expect(fd.getAll("batchId")).toEqual(["11", "12"]);
    expect(fd.get("number")).toBe("UZ-24-1");
    expect(fd.get("issuedOn")).toBe("2026-12-10");
    expect(fd.get("validUntil")).toBe("2028-12-10");
    expect((fd.get("file") as File).name).toBe("sert.pdf");
  });
});
