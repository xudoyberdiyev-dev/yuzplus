import { screen } from "@testing-library/react";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { HealthScreen } from "./health-screen";

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));

const base = {
  checkedAt: "2026-12-28T11:40:12Z",
  startedAt: "2026-12-28T03:00:00Z",
  version: "c6bba18",
  databaseOk: true,
  databaseMs: 4,
  databaseSizeMb: 1840,
  platformMigration: "27",
  companyMigration: "206",
  companies: 5,
  companiesBehind: 0,
  failedMigrations: 0,
  errors24h: 0,
  errors: [] as unknown[],
};
const state: { permissions: string[]; data: unknown; isError: boolean } = { permissions: [], data: undefined, isError: false };
const called = vi.fn();

vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "yordam", permissions: state.permissions } }),
    usePlatformHealth: (enabled: boolean) => {
      called(enabled);
      return { isError: state.isError, isFetching: false, error: new Error("x"), data: state.data, refetch: vi.fn() };
    },
  };
});

beforeEach(() => {
  state.permissions = ["system.health"];
  state.isError = false;
  state.data = base;
  called.mockClear();
});

describe("SA-KARKAS: Platforma holati", () => {
  it("hammasi joyida: versiya, baza, migratsiyalar; xato yoʻq", () => {
    render(<HealthScreen />);
    expect(screen.getByText(/Hammasi joyida/)).toBeInTheDocument();
    expect(screen.getByText("c6bba18")).toBeInTheDocument();
    expect(screen.getByText("P27")).toBeInTheDocument();
    expect(screen.getByText("V206")).toBeInTheDocument();
    expect(screen.getByText(/^1.840 MB$/)).toBeInTheDocument();
    expect(screen.getAllByText("Xato yoʻq").length).toBeGreaterThan(0);
  });
  it("xato guruhlari va muammo bannerlari", () => {
    state.data = {
      ...base,
      databaseOk: true,
      companiesBehind: 1,
      errors24h: 7,
      errors: [
        {
          exception: "IllegalStateException",
          path: "GET /api/orders",
          count: 5,
          companies: 1,
          platformCount: 0,
          companyId: 3,
          companyName: "Malham Farm",
          firstAt: base.checkedAt,
          lastAt: base.checkedAt,
        },
        {
          exception: "TimeoutException",
          path: "POST /api/reports",
          count: 2,
          companies: 2,
          platformCount: 0,
          firstAt: base.checkedAt,
          lastAt: base.checkedAt,
        },
        {
          exception: "NullPointerException",
          path: "GET /api/platform/companies",
          count: 3,
          companies: 0,
          platformCount: 3,
          firstAt: base.checkedAt,
          lastAt: base.checkedAt,
        },
      ],
    };
    render(<HealthScreen />);
    expect(screen.getByRole("alert")).toHaveTextContent("1 ta muammo");
    expect(screen.getByRole("link", { name: "Malham Farm" })).toHaveAttribute("href", "/admin/companies/3");
    expect(screen.getByText("2 kompaniya")).toBeInTheDocument();
    expect(screen.getByText("Kompaniyasiz (platforma)")).toBeInTheDocument();
    expect(screen.queryByText("0 kompaniya")).not.toBeInTheDocument();
    expect(screen.getByText("3 guruh · 7 marta")).toBeInTheDocument();
    // toza guruhlarda platforma qoʻshimchasi yoʻq
    expect(screen.queryByText(/kompaniyasiz \(platforma\):/)).not.toBeInTheDocument();
  });
  it("aralash guruh: kompaniya va platforma qismi ikkalasi belgilanadi", () => {
    state.data = {
      ...base,
      databaseOk: true,
      errors24h: 1255,
      errors: [
        {
          exception: "IllegalStateException",
          path: "GET /api/orders",
          count: 1250,
          companies: 1,
          platformCount: 1240,
          companyId: 3,
          companyName: "Malham Farm",
          firstAt: base.checkedAt,
          lastAt: base.checkedAt,
        },
        {
          exception: "TimeoutException",
          path: "POST /api/reports",
          count: 5,
          companies: 2,
          platformCount: 1,
          firstAt: base.checkedAt,
          lastAt: base.checkedAt,
        },
      ],
    };
    render(<HealthScreen />);
    expect(screen.getByRole("link", { name: "Malham Farm" })).toHaveAttribute("href", "/admin/companies/3");
    expect(screen.getByText("+ kompaniyasiz (platforma): 1 240 marta")).toBeInTheDocument();
    expect(screen.getByText("2 kompaniya")).toBeInTheDocument();
    expect(screen.getByText("+ kompaniyasiz (platforma): 1 marta")).toBeInTheDocument();
    expect(screen.queryByText("Kompaniyasiz (platforma)")).not.toBeInTheDocument();
  });
  it("oxirgi maʼlum holat (yangilash xatosi), xato va ruxsat yoʻq", () => {
    state.isError = true;
    const a = render(<HealthScreen />);
    expect(screen.getByText(/Monitoring maʼlumotlari olinmadi/)).toBeInTheDocument();
    a.unmount();
    state.data = undefined;
    const b = render(<HealthScreen />);
    expect(screen.getByText(/Platforma holati olinmadi/)).toBeInTheDocument();
    b.unmount();
    state.permissions = ["billing.view"];
    called.mockClear();
    render(<HealthScreen />);
    expect(screen.getByText("Bu boʻlim sizning rolingizga yopiq")).toBeInTheDocument();
    expect(called).toHaveBeenCalledWith(false);
  });
});
