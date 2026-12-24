/**
 * CSV katagi Excel/LibreOffice’da formula sifatida oʻqilmasligi uchun (backend `ExcelText.dangerous` bilan bir xil):
 * TAB/CR bilan yoki boshidagi boʻshliqlardan keyin `=`, `+`, `-`, `@` bilan boshlansa — xavfli.
 */
export function formulaLike(value: string): boolean {
  if (!value) return false;
  if (value[0] === "\t" || value[0] === "\r") return true;
  const first = value.match(/\S/u)?.[0];
  return first === "=" || first === "+" || first === "-" || first === "@";
}

/** Xavfli katak oldiga «'» qoʻyadi (matn sifatida ochiladi); boshqasi oʻzgarmaydi. */
export function csvSafe(value: string): string {
  return formulaLike(value) ? `'${value}` : value;
}
