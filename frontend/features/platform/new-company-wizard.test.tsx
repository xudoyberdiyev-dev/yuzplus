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
    activeCompanies: 0,
    trialCompanies: 0,
    maxBranches: 3,
    maxUsers: 25,
    maxWarehouses: 3,
    modules: ["mod_batch_expiry", "mod_marking", "mod_driver_app", "mod_pharma"],
    price: "1200000.00",
    status: "ACTIVE",
  },
];

type MutateOpts = { onSuccess?: (r: unknown) => void; onError?: (e: unknown) => void };
type Current = { id: number; kind: "OFFER" | "PRIVACY" | "PERSONAL_DATA"; version: string; effectiveOn: string };
const state: {
  permissions: string[];
  mutate: (body: unknown, o: MutateOpts) => void;
  legal: Current[] | undefined;
  legalError: boolean;
  refetch: () => void;
} = { permissions: [], mutate: () => {}, legal: [], legalError: false, refetch: () => {} };

// SA6-6b: amaldagi hujjat versiyalari
vi.mock("./legal", async (orig) => {
  const real = await orig<typeof import("./legal")>();
  return {
    ...real,
    useLegalCurrent: () => ({ data: state.legal, isError: state.legalError, refetch: () => state.refetch() }),
  };
});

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
    state.legal = [];
    state.legalError = false;
    state.refetch = () => {};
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

  it("SA6-6b: amaldagi versiyalar belgilash matnida, PDF havolasi bor va soʻrovda yuboriladi", async () => {
    state.legal = [
      { id: 7, kind: "PRIVACY", version: "1.3", effectiveOn: "2026-11-20" },
      { id: 5, kind: "OFFER", version: "2.1", effectiveOn: "2026-09-01" },
    ];
    let body: unknown = null;
    state.mutate = (b) => {
      body = b;
    };
    render(<NewCompanyWizard />);
    await fillToSummary();
    expect(
      screen.getByText("Mijoz amaldagi hujjatlar bilan tanishtirildi: Ommaviy oferta (2.1-versiya), Maxfiylik siyosati (1.3-versiya)"),
    ).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Ommaviy oferta 2.1 · PDF" })).toHaveAttribute("href", "/api/platform/legal/5/pdf");
    expect(body).toMatchObject({ name: "Shifo Farm", legalAccepted: [5, 7] });
  });

  it("SA6-6b: versiyalar yuklanmasa — kompaniya yaratilmaydi, xato va qayta yuklash", async () => {
    state.legal = undefined;
    state.legalError = true;
    const mutate = vi.fn();
    state.mutate = mutate;
    render(<NewCompanyWizard />);
    await fillToSummary();
    expect(mutate).not.toHaveBeenCalled();
    expect(screen.getAllByText(/Amaldagi hujjat versiyalari yuklanmadi/).length).toBeGreaterThan(0);
    expect(screen.getByRole("button", { name: "Qayta yuklash" })).toBeInTheDocument();
  });

  it("SA6-6b: 409 legal.onboardingStale — belgi olinadi, roʻyxat yangilanadi", async () => {
    state.legal = [{ id: 5, kind: "OFFER", version: "2.1", effectiveOn: "2026-09-01" }];
    const refetch = vi.fn();
    state.refetch = refetch;
    state.mutate = (_b, o) => o.onError?.(new ApiError(409, { code: "legal.onboardingStale", detail: "Hujjat versiyalari yangilandi." }));
    render(<NewCompanyWizard />);
    await fillToSummary();
    expect(screen.getByRole("checkbox")).not.toBeChecked();
    expect(screen.getByText("Hujjat versiyalari yangilandi.")).toBeInTheDocument();
    expect(refetch).toHaveBeenCalled();
  });
});
