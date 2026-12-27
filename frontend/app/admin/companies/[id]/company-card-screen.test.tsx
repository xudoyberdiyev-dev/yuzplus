import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { CompanyRow } from "@/features/platform/api";
import type { AutoInvoiceStatus } from "@/features/platform/billing";
import { CompanyCardScreen } from "./company-card-screen";

const state: { permissions: string[]; company: CompanyRow; auto: AutoInvoiceStatus | undefined; autoEnabled: boolean[] } = {
  permissions: [],
  company: {} as CompanyRow,
  auto: undefined,
  autoEnabled: [],
};

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock("@/features/platform/company-overview", () => ({
  CompanyOverview: ({ showPayment }: { showPayment?: boolean }) => <div>{showPayment ? "overview+payment" : "overview"}</div>,
  NoticeBar: () => null,
}));
vi.mock("@/features/platform/modules-card", () => ({ ModulesCard: () => <div>modules</div> }));
vi.mock("@/features/platform/company-billing", async (orig) => {
  const real = await orig<typeof import("@/features/platform/company-billing")>();
  return {
    ...real,
    CompanyBilling: ({ company, canManage, currentTariff }: { company: { id: number }; canManage: boolean; currentTariff: string }) => (
      <div data-testid="billing-tab">{`${company.id}:${canManage ? "manage" : "view"}:${currentTariff}`}</div>
    ),
  };
});
vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "egasi", permissions: state.permissions } }),
    useCompanyCard: () => ({ isSuccess: true, isError: false, data: { company: state.company, schema: "c7", recentAudit: [] } }),
    useTariffs: () => ({ isPending: false, isError: false, data: [{ code: "BUSINESS", name: "Biznes" }] }),
    useCompanyAutoInvoice: (_id: number, enabled: boolean) => {
      state.autoEnabled.push(enabled);
      return { isError: false, data: enabled ? state.auto : undefined };
    },
  };
});

const base: CompanyRow = {
  id: 7,
  name: "Shifo-Nur Farm",
  tin: "305482917",
  industry: "PHARMA",
  status: "ACTIVE",
  createdAt: "2026-03-30T05:00:00Z",
  employees: 18,
  tariff: "BUSINESS",
};

describe("SA3-4 kompaniya kartasi: «Obuna va toʻlovlar» varagʻi va belgilar", () => {
  beforeEach(() => {
    state.permissions = ["companies.view", "billing.view", "billing.manage"];
    state.company = { ...base };
    state.auto = undefined;
    state.autoEnabled = [];
  });

  it("billing.view bor — varaq koʻrinadi, ochiladi (kompaniya id si bilan)", async () => {
    render(<CompanyCardScreen id={7} />);
    await userEvent.click(screen.getByRole("tab", { name: "Obuna va toʻlovlar" }));
    expect(screen.getByTestId("billing-tab")).toHaveTextContent("7:manage:Biznes");
  });

  it("Sotuv — faqat koʻrish rejimi uzatiladi", async () => {
    state.permissions = ["companies.view", "billing.view"];
    render(<CompanyCardScreen id={7} />);
    await userEvent.click(screen.getByRole("tab", { name: "Obuna va toʻlovlar" }));
    expect(screen.getByTestId("billing-tab")).toHaveTextContent("7:view");
  });

  it("audit.view yoʻq — «Faollik jurnali» varagʻi yoʻq; Egasida — bor", () => {
    const { unmount } = render(<CompanyCardScreen id={7} />);
    expect(screen.queryByRole("tab", { name: "Faollik jurnali" })).not.toBeInTheDocument();
    unmount();
    state.permissions = ["companies.view", "billing.view", "audit.view"];
    render(<CompanyCardScreen id={7} />);
    expect(screen.getByRole("tab", { name: "Faollik jurnali" })).toBeInTheDocument();
  });

  it("billing.view yoʻq (Qoʻllab-quvvatlash) — varaq yoʻq, avto-faktura soʻrovi yuborilmaydi", () => {
    state.permissions = ["companies.view"];
    state.auto = { enabled: true, state: "STALLED", periodStart: "2026-12-13", periodEnd: "2027-01-12" };
    render(<CompanyCardScreen id={7} />);
    expect(screen.queryByRole("tab", { name: "Obuna va toʻlovlar" })).not.toBeInTheDocument();
    expect(state.autoEnabled.every((e) => !e)).toBe(true);
    expect(screen.queryByTestId("notice-auto-stalled")).not.toBeInTheDocument();
  });

  it("sarlavhada «Toʻlov kutilmoqda» (kun soni — «Keyingi toʻlov» da); toʻxtatilganda — «Toʻxtatilgan»", () => {
    state.company = { ...base, paymentOverdueDays: 12 };
    const { unmount } = render(<CompanyCardScreen id={7} />);
    expect(screen.getByTestId("badge-payment-awaited")).toHaveTextContent(/^Toʻlov kutilmoqda$/);
    expect(screen.queryByText("Faol")).not.toBeInTheDocument();
    expect(screen.getByText("overview+payment")).toBeInTheDocument();
    unmount();
    state.company = { ...base, status: "SUSPENDED", paymentOverdueDays: 20 };
    render(<CompanyCardScreen id={7} />);
    expect(screen.queryByTestId("badge-payment-awaited")).not.toBeInTheDocument();
  });

  it("billing.view yoʻq — «Toʻlov kutilmoqda» belgisi koʻrinmaydi", () => {
    state.permissions = ["companies.view"];
    state.company = { ...base, paymentOverdueDays: 12 };
    render(<CompanyCardScreen id={7} />);
    expect(screen.queryByTestId("badge-payment-awaited")).not.toBeInTheDocument();
    expect(screen.getByText("overview")).toBeInTheDocument();
  });

  it("avto-faktura toʻxtagan — «davrni qoʻlda chiqaring» belgisi", () => {
    state.auto = { enabled: true, state: "STALLED", periodStart: "2026-12-13", periodEnd: "2027-01-12" };
    render(<CompanyCardScreen id={7} />);
    expect(screen.getByTestId("notice-auto-stalled")).toHaveTextContent(
      "Avto-faktura toʻxtagan — davrni qoʻlda chiqaring: 13.12.2026 – 12.01.2027",
    );
  });
});
