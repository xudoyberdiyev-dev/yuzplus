import { screen, within } from "@testing-library/react";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { TariffsScreen } from "./tariffs-screen";

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));

const tariff = (id: number, code: string, name: string, price: string | null, modules: string[], extra = {}) => ({
  id,
  code,
  name,
  price,
  maxBranches: id,
  maxUsers: id * 10,
  maxWarehouses: id,
  extraBranchPrice: price === null ? null : "250000.00",
  extraUserPrice: price === null ? null : "150000.00",
  modules,
  status: "ACTIVE",
  companies: 3,
  activeCompanies: 2,
  trialCompanies: 1,
  ...extra,
});

const state: { permissions: string[]; data: unknown; isError: boolean } = { permissions: [], data: undefined, isError: false };
const tariffsCalled = vi.fn();

vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "egasi", permissions: state.permissions } }),
    useTariffs: (enabled: boolean) => {
      tariffsCalled(enabled);
      return { isError: state.isError, error: new Error("x"), data: state.data, refetch: vi.fn() };
    },
  };
});

beforeEach(() => {
  state.permissions = ["tariffs.view"];
  state.isError = false;
  state.data = [
    tariff(1, "START", "Start", "750000.00", ["mod_batch_expiry", "mod_pharma"]),
    tariff(2, "BUSINESS", "Biznes", "1200000.00", ["mod_batch_expiry", "mod_marking", "mod_pharma"], { status: "ARCHIVED" }),
  ];
  tariffsCalled.mockClear();
});

describe("SA-KARKAS: Tariflar va modullar (faqat koʻrish)", () => {
  it("tariflar ustunlarda: narx, obunalar, limitlar, modullar; tahrirlash tugmasi yoʻq", () => {
    render(<TariffsScreen />);
    expect(screen.getByRole("heading", { level: 1, name: "Tariflar va modullar" })).toBeInTheDocument();
    expect(screen.getByRole("columnheader", { name: /Start/ })).toHaveTextContent("750\u00a0000,00");
    expect(screen.getByRole("columnheader", { name: /Biznes/ })).toHaveTextContent("Arxivlangan");
    expect(screen.getByText("4 faol obuna · 2 sinovda")).toBeInTheDocument();
    const marking = screen.getByRole("row", { name: /Markirovka/ });
    expect(within(marking).getByText("Kirmaydi")).toBeInTheDocument();
    expect(within(marking).getByText("Kiritilgan")).toBeInTheDocument();
    expect(screen.getByRole("row", { name: /Har qoʻshimcha filial/ })).toHaveTextContent("250\u00a0000,00");
    expect(screen.queryByRole("button", { name: /Tahrirlash|Tarif qoʻshish/ })).toBeNull();
    expect(screen.getByText(/faqat koʻrish mumkin/)).toBeInTheDocument();
  });
  it("narx kelmasa — oshish bloki koʻrsatilmaydi", () => {
    state.data = [tariff(1, "START", "Start", null, [])];
    render(<TariffsScreen />);
    expect(screen.queryByText("Limitdan oshish, soʻm/oy")).toBeNull();
  });
  it("boʻsh, xato va ruxsat yoʻq holatlari", () => {
    state.data = [];
    const { unmount } = render(<TariffsScreen />);
    expect(screen.getByText("Tariflar yoʻq")).toBeInTheDocument();
    unmount();
    state.data = undefined;
    state.isError = true;
    const second = render(<TariffsScreen />);
    expect(screen.getByText(/Tariflar yuklanmadi/)).toBeInTheDocument();
    second.unmount();
    state.permissions = ["support.work"];
    tariffsCalled.mockClear();
    render(<TariffsScreen />);
    expect(screen.getByText("Bu boʻlim sizning rolingizga yopiq")).toBeInTheDocument();
    expect(tariffsCalled).toHaveBeenCalledWith(false);
  });
});
