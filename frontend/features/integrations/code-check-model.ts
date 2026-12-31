import type { components } from "@/lib/api/schema";

export type CodeCheckView = components["schemas"]["CodeCheckView"];
export type CodeCheckLatest = components["schemas"]["CodeCheckLatest"];
export type CodeProblem = components["schemas"]["CodeProblem"];
export type CodeIssue = CodeProblem["issue"];

/** Natija ohangi: aniq muammo — xato (qizil); faqat tekshirib boʻlmagan — ogohlantirish; hammasi toʻgʻri — muvaffaqiyat. */
export function checkTone(v: Pick<CodeCheckView, "problems" | "unverified">): "success" | "warning" | "danger" {
  if (v.problems > 0) return "danger";
  if (v.unverified > 0) return "warning";
  return "success";
}

/** Kod holati ohangi: UNVERIFIED — ogohlantirish (buyurtmani toʻxtatmaydi), qolgan muammolar — xato. */
export function issueTone(issue: CodeIssue): "success" | "warning" | "danger" {
  if (issue === "OK") return "success";
  return issue === "UNVERIFIED" ? "warning" : "danger";
}

/** Qatʼiy rejimda yakunlash toʻxtaydimi (server bilan bir xil: faqat aniq muammo yoki eskirgan natija). */
export function blocksFinish(v: Pick<CodeCheckView, "strict" | "problems" | "stale">): boolean {
  return v.strict && (v.problems > 0 || v.stale);
}

/** Qatʼiy rejimda tekshiruv umuman yoʻq — yakunlash uchun avval tekshirish kerak (server: integration.codes.checkRequired). */
export function needsCheck(l: Pick<CodeCheckLatest, "strict" | "last"> | undefined): boolean {
  return !!l && l.strict && !l.last;
}
