import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api/errors";
import { renderIntl as render } from "@/test/render";
import type { TariffRow } from "./api";
import { NewCompanyWizard } from "./new-company-wizard";

const push = vi.fn();
vi.mock("next/navigation", () => ({ useRouter: () => ({ push, replace: vi.fn() }) }));
vi.mock("./platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));

const tariffs: TariffRow[] = [
  {
    id: 1,
    code: "BUSINESS",
    name: "Biznes",
    companies: 0,
    maxBranches: 3,
    maxUsers: 25,
    maxWarehouses: 3,
    modules: ["mod_batch_expiry", "mod_marking", "mod_driver_app", "mod_pharma"],
    price: "1200000.00",
    status: "ACTIVE",
  },
];

type MutateOpts = { onSuccess?: (r: unknown) => void; onError?: (e: unknown) => void };
const state: { permissions: string[]; mutate: (body: unknown, o: MutateOpts) => void } = { permissions: [], mutate: () => {} };

vi.mock("./api", async (orig) => {
  const real = await orig<typeof import("./api")>();
  return {
    ...real,
    usePlatformMe: () => ({
      isSuccess: true,
      isPending: false,
      isError: false,
      error: null,
      data: { login: "egasi", permissions: state.permissions },
    }),
    useTariffs: () => ({ isPending: false, isError: false, data: tariffs }),
    useCompanies: () => ({ isPending: false, isError: false, data: { companies: [] } }),
    useCreateCompany: () => ({ isPending: false, reset: vi.fn(), mutate: (b: unknown, o: MutateOpts) => state.mutate(b, o) }),
  };
});

async function fillToSummary() {
  const u = userEvent.setup();
  await u.type(screen.getByLabelText(/^STIR/), "305482917");
  await u.type(screen.getByLabelText(/^Kompaniya nomi/), "Shifo Farm");
  await u.click(screen.getByRole("button", { name: "Davom etish" }));
  await u.click(screen.getByRole("button", { name: "Davom etish" }));
  await u.type(screen.getByLabelText(/^Direktorning ismi/), "Aziz Karimov");
  await u.click(screen.getByRole("button", { name: "Davom etish" }));
  await u.click(screen.getByRole("checkbox"));
  await u.click(screen.getByRole("button", { name: "Kompaniyani yaratish" }));
}

describe("NewCompanyWizard (SA2-5)", () => {
  beforeEach(() => {
    state.permissions = ["companies.create"];
    state.mutate = () => {};
    push.mockReset();
  });

  it("ruxsat yoʻq — ruxsat holati, «Ustadan chiqish» koʻrinmaydi", () => {
    state.permissions = ["companies.view"];
    render(<NewCompanyWizard />);
    expect(screen.queryByRole("button", { name: "Ustadan chiqish" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Davom etish" })).toBeNull();
  });

  it("409 company.tinTaken — 1-qadamga qaytadi va xato STIR maydonida", async () => {
    state.mutate = (_b, o) =>
      o.onError?.(new ApiError(409, { code: "company.tinTaken", detail: "Bu STIR bilan kompaniya roʻyxatdan oʻtgan: Shifo-Nur." }));
    render(<NewCompanyWizard />);
    await fillToSummary();
    expect(screen.getByLabelText(/^STIR/)).toHaveValue("305482917");
    expect(screen.getByText(/roʻyxatdan oʻtgan: Shifo-Nur/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Davom etish" })).toBeInTheDocument();
  });

  it("muvaffaqiyat — login va vaqtinchalik parol bir marta koʻrsatiladi", async () => {
    state.mutate = (_b, o) => o.onSuccess?.({ id: 42, directorLogin: "aziz.karimov", temporaryPassword: "Tmp-12345" });
    render(<NewCompanyWizard />);
    await fillToSummary();
    expect(screen.getByText("Shifo Farm yaratildi")).toBeInTheDocument();
    expect(screen.getByText("aziz.karimov")).toBeInTheDocument();
    expect(screen.getByText("Tmp-12345")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Kompaniya kartasini ochish" }));
    expect(push).toHaveBeenCalledWith("/admin/companies/42");
  });
});
