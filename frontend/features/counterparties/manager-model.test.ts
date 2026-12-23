import { describe, expect, it } from "vitest";
import { assignBody, scopesFor, toRequest, type AssignForm } from "./manager-model";
import { EMPTY_FILTERS, NO_MANAGER, activeFilterCount, applyFilters, managerMatches, type OverviewLike } from "./overview-model";

const form = (p: Partial<AssignForm>): AssignForm => ({
  scope: "ALL",
  employeeId: "7",
  branchId: null,
  zoneId: null,
  fromEmployeeId: null,
  onlyUnassigned: false,
  ...p,
});

const row = (id: number, manager: OverviewLike["manager"]): OverviewLike => ({
  id,
  tin: "302118447",
  name: `Dorixona ${id}`,
  branches: ["TSH"],
  inScope: true,
  controlledAllowed: false,
  status: "ACTIVE",
  debt: "0.00",
  overdue: "0.00",
  maxOverdueDays: 0,
  agingBuckets: [],
  priceTypes: [],
  operators: [],
  buyers: [],
  createdOn: "2026-01-10",
  manager,
});

describe("V2-M2 masʼul menejer — ommaviy biriktirish", () => {
  it("doira uchun kerakli tanlov boʻlmasa soʻrov yuborilmaydi", () => {
    expect(assignBody(form({ scope: "BRANCH" }), [])).toBeNull();
    expect(assignBody(form({ scope: "ZONE" }), [])).toBeNull();
    expect(assignBody(form({ scope: "SELECTED" }), [])).toBeNull();
    expect(assignBody(form({ scope: "FROM_EMPLOYEE" }), [])).toBeNull();
    // oʻziga oʻtkazish — maʼnosiz
    expect(assignBody(form({ scope: "FROM_EMPLOYEE", fromEmployeeId: "7" }), [])).toBeNull();
  });

  it("server soʻrovini toʻgʻri yigʻadi", () => {
    expect(assignBody(form({ scope: "BRANCH", branchId: "3", onlyUnassigned: true }), [])).toEqual({
      scope: "BRANCH",
      employeeId: 7,
      branchId: 3,
      zoneId: null,
      ids: null,
      fromEmployeeId: null,
      onlyUnassigned: true,
    });
    expect(assignBody(form({ scope: "SELECTED" }), [5, 6])?.ids).toEqual([5, 6]);
    expect(assignBody(form({ scope: "ZONE", zoneId: "9" }), [])?.zoneId).toBe(9);
    const transfer = assignBody(form({ scope: "FROM_EMPLOYEE", fromEmployeeId: "4", onlyUnassigned: true }), []);
    expect(transfer?.fromEmployeeId).toBe(4);
    // oʻtkazishda «faqat masʼulsiz» maʼnosiz — yuborilmaydi
    expect(transfer?.onlyUnassigned).toBe(false);
  });

  it("«Masʼulni olib tashlash» — employeeId null", () => {
    const body = assignBody(form({ employeeId: NO_MANAGER }), []);
    expect(body?.employeeId).toBeNull();
    // NULL maydon yuborilmaydi — server uni NULL (olib tashlash) deb oladi
    expect(body && "employeeId" in JSON.parse(JSON.stringify(toRequest(body)))).toBe(false);
  });

  it("tanlangan mijoz boʻlsa «Tanlanganlar» birinchi", () => {
    expect(scopesFor(0)).not.toContain("SELECTED");
    expect(scopesFor(2)[0]).toBe("SELECTED");
  });
});

describe("V2-M2 «Masʼul» filtri", () => {
  const rows = [row(1, { id: 7, name: "Aziza" }), row(2, null), row(3, { id: 8, name: "Bobur" })];

  it("xodim va «Masʼuli yoʻq» boʻyicha", () => {
    expect(managerMatches(rows[1], NO_MANAGER)).toBe(true);
    expect(managerMatches(rows[0], NO_MANAGER)).toBe(false);
    expect(applyFilters(rows, { ...EMPTY_FILTERS, managers: [NO_MANAGER] }, "2026-12-23", true).map((r) => r.id)).toEqual([2]);
    expect(applyFilters(rows, { ...EMPTY_FILTERS, managers: ["7", NO_MANAGER] }, "2026-12-23", true).map((r) => r.id)).toEqual([1, 2]);
    expect(applyFilters(rows, EMPTY_FILTERS, "2026-12-23", true)).toHaveLength(3);
    expect(activeFilterCount({ ...EMPTY_FILTERS, managers: ["8"] })).toBe(1);
  });
});
