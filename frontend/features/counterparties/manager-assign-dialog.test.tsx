import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { ManagerAssignDialog } from "./manager-assign-dialog";

const state: { previewArgs: unknown[]; assigned: unknown[]; changed: number; fail: boolean } = {
  previewArgs: [],
  assigned: [],
  changed: 12,
  fail: false,
};

vi.mock("./api", async (orig) => {
  const real = await orig<typeof import("./api")>();
  return {
    ...real,
    useAssignManagers: () => ({ mutate: (body: unknown) => state.assigned.push(body), isPending: false, error: null }),
    useManagerAssignPreview: (body: unknown) => {
      state.previewArgs.push(body);
      if (body === null) return { data: undefined, isPending: true, isError: false, error: null };
      if (state.fail) return { data: undefined, isPending: false, isError: true, error: new Error("Ruxsat yoʻq") };
      return { data: { changed: state.changed }, isPending: false, isError: false, error: null };
    },
  };
});
vi.mock("@/features/auth/session", async (orig) => ({
  ...(await orig<typeof import("@/features/auth/session")>()),
  useMe: () => ({ data: { allBranches: true, branchId: null } }),
}));
vi.mock("@/features/employees/api", async (orig) => ({
  ...(await orig<typeof import("@/features/employees/api")>()),
  useBranches: () => ({ data: [{ id: 5, name: "Samarqand", active: true }] }),
}));
vi.mock("@/features/products/api", async (orig) => ({
  ...(await orig<typeof import("@/features/products/api")>()),
  useEmployeeOptions: () => ({ data: [{ id: 11, fullName: "Ali Valiyev", roleName: "Operator" }], isPending: false }),
}));
vi.mock("@/features/sales-zones/api", async (orig) => ({
  ...(await orig<typeof import("@/features/sales-zones/api")>()),
  useSalesZones: () => ({ data: [], isPending: false }),
}));

beforeEach(() => {
  state.previewArgs = [];
  state.assigned = [];
  state.changed = 12;
  state.fail = false;
});

async function pickEmployee() {
  await userEvent.click(screen.getByRole("combobox", { name: /Yangi masʼul/ }));
  await userEvent.click(screen.getByRole("option", { name: /Ali Valiyev/ }));
}

describe("V2-M2 ommaviy masʼul biriktirish oynasi", () => {
  it("yuqori panelda tanlangan filial boshlangʻich doira; tasdiqlashdan oldin taʼsir soni", async () => {
    render(<ManagerAssignDialog open onClose={() => {}} selectedIds={[]} branchId={5} fromOptions={[]} onDone={() => {}} />);
    expect(screen.getByRole("radio", { name: "Filial mijozlari" })).toBeChecked();
    // Barcha filiallarni koʻradigan xodimga «hammasi» aniq yoziladi
    expect(screen.getByRole("radio", { name: "Barcha filiallardagi mijozlar" })).not.toBeChecked();
    expect(screen.getByRole("button", { name: "Biriktirish" })).toBeDisabled();

    await pickEmployee();
    expect(state.previewArgs.at(-1)).toMatchObject({ scope: "BRANCH", branchId: 5, employeeId: 11 });
    expect(screen.getByText("Oʻzgaradigan mijozlar: 12")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Biriktirish" }));
    expect(state.assigned).toHaveLength(1);
    expect(state.assigned[0]).toMatchObject({ scope: "BRANCH", branchId: 5, employeeId: 11 });
    expect(state.assigned[0]).not.toHaveProperty("dryRun");
  });

  it("oʻzgaradigan mijoz yoʻq — tugma oʻchiq", async () => {
    state.changed = 0;
    render(<ManagerAssignDialog open onClose={() => {}} selectedIds={[]} fromOptions={[]} onDone={() => {}} />);
    expect(screen.getByRole("radio", { name: "Barcha filiallardagi mijozlar" })).toBeChecked();
    await pickEmployee();
    expect(screen.getByText(/Bu tanlovda oʻzgaradigan mijoz yoʻq/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Biriktirish" })).toBeDisabled();
    expect(state.assigned).toEqual([]);
  });

  it("sanash xato bersa — xato koʻrinadi va tugma oʻchiq", async () => {
    state.fail = true;
    render(<ManagerAssignDialog open onClose={() => {}} selectedIds={[]} fromOptions={[]} onDone={() => {}} />);
    await pickEmployee();
    expect(screen.getByText("Ruxsat yoʻq")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Biriktirish" })).toBeDisabled();
  });
});
