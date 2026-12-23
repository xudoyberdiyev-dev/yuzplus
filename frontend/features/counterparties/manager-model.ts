// V2-M2 «Masʼul menejer»: ommaviy biriktirish oynasining sof mantiqi (testlar uchun mustaqil).

export type ManagerScope = "ALL" | "BRANCH" | "ZONE" | "SELECTED" | "FROM_EMPLOYEE";

export interface AssignForm {
  scope: ManagerScope;
  /** Yangi masʼul (xodim id), NO_MANAGER yoki null — olib tashlash */
  employeeId: string | null;
  branchId: string | null;
  zoneId: string | null;
  fromEmployeeId: string | null;
  onlyUnassigned: boolean;
}

export interface AssignBody {
  scope: ManagerScope;
  employeeId: number | null;
  branchId: number | null;
  zoneId: number | null;
  ids: number[] | null;
  fromEmployeeId: number | null;
  onlyUnassigned: boolean;
}

const num = (v: string | null) => (v && /^\d+$/.test(v) ? Number(v) : null);

/** Toʻliq boʻlmasa (doira uchun kerakli tanlov yoʻq) — null; aks holda server soʻrovi. */
export function assignBody(f: AssignForm, selectedIds: number[]): AssignBody | null {
  const body: AssignBody = {
    scope: f.scope,
    employeeId: num(f.employeeId),
    branchId: null,
    zoneId: null,
    ids: null,
    fromEmployeeId: null,
    onlyUnassigned: f.scope !== "FROM_EMPLOYEE" && f.onlyUnassigned,
  };
  switch (f.scope) {
    case "ALL":
      return body;
    case "BRANCH":
      body.branchId = num(f.branchId);
      return body.branchId === null ? null : body;
    case "ZONE":
      body.zoneId = num(f.zoneId);
      return body.zoneId === null ? null : body;
    case "SELECTED":
      body.ids = selectedIds;
      return selectedIds.length === 0 ? null : body;
    case "FROM_EMPLOYEE":
      body.fromEmployeeId = num(f.fromEmployeeId);
      return body.fromEmployeeId === null || body.fromEmployeeId === body.employeeId ? null : body;
  }
}

/** Doira roʻyxati: tanlangan mijoz boʻlmasa «Tanlanganlar» koʻrsatilmaydi. */
export function scopesFor(selectedCount: number): ManagerScope[] {
  return selectedCount > 0 ? ["SELECTED", "ALL", "BRANCH", "ZONE", "FROM_EMPLOYEE"] : ["ALL", "BRANCH", "ZONE", "FROM_EMPLOYEE"];
}

/** Server soʻrovi: NULL maydonlar yuborilmaydi (server ularni NULL deb oladi). */
export function toRequest(b: AssignBody) {
  return {
    scope: b.scope,
    onlyUnassigned: b.onlyUnassigned,
    employeeId: b.employeeId ?? undefined,
    branchId: b.branchId ?? undefined,
    zoneId: b.zoneId ?? undefined,
    ids: b.ids ?? undefined,
    fromEmployeeId: b.fromEmployeeId ?? undefined,
  };
}
