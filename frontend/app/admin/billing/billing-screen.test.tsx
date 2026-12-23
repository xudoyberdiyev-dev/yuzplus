import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { formatMoney } from "@/lib/format";
import { renderIntl as render } from "@/test/render";
import type { BillingDebtorList, BillingOverview } from "@/features/platform/billing";
import { BillingScreen } from "./billing-screen";

const state: { permissions: string[]; overview: BillingOverview | undefined; debtors: BillingDebtorList | undefined } = {
  permissions: [],
  overview: undefined,
  debtors: undefined,
};

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "egasi", permissions: state.permissions } }),
    useBillingOverview: () => ({ isError: false, data: state.overview, refetch: vi.fn() }),
    useBillingDebtors: () => ({ isError: false, data: state.debtors, refetch: vi.fn() }),
  };
});

const overview: BillingOverview = {
  from: "2026-12-01",
  to: "2026-12-31",
  today: "2026-12-23",
  received: "1500000.00",
  expected: "1200000.00",
  debt: "3900000.00",
  advance: "300000.00",
  companies: [{ id: 7, name: "Shifo-Nur Farm" }],
  invoices: [
    {
      id: 1,
      number: "HF-2026-0412",
      companyId: 7,
      tariff: "BUSINESS",
      periodStart: "2026-12-01",
      periodEnd: "2026-12-31",
      dueDate: "2026-12-10",
      amount: "1200000.00",
      paid: "0.00",
      remaining: "1200000.00",
      status: "OVERDUE",
      createdAt: "2026-12-01T05:00:00Z",
      lines: [],
    },
  ],
  payments: [],
};

const debtors: BillingDebtorList = {
  today: "2026-12-23",
  debtors: [
    {
      companyId: 7,
      companyName: "Shifo-Nur Farm",
      companyStatus: "ACTIVE",
      debt: "1200000.00",
      overdueDebt: "1200000.00",
      oldestInvoiceId: 1,
      oldestInvoiceNumber: "HF-2026-0412",
      oldestDueDate: "2026-12-10",
      daysOverdue: 13,
      suspendOn: "2026-12-24",
      stage: "WARNING",
    },
  ],
};

describe("SA3-3 /admin/billing", () => {
  beforeEach(() => {
    state.permissions = ["billing.view"];
    state.overview = overview;
    state.debtors = debtors;
  });

  it("KPI, hisob-fakturalar (holat), faqat koʻrish ogohlantirishi", () => {
    render(<BillingScreen />);
    expect(screen.getByText("Toʻlovlar va hisob-fakturalar")).toBeInTheDocument();
    expect(screen.getByText(/Siz bu boʻlimni faqat koʻrasiz/)).toBeInTheDocument();
    expect(document.body.textContent).toContain(formatMoney("3900000.00"));
    expect(screen.getByText("HF-2026-0412")).toBeInTheDocument();
    expect(screen.getByText("Shifo-Nur Farm")).toBeInTheDocument();
    expect(screen.getByText("Muddati oʻtgan")).toBeInTheDocument();
    expect(screen.getByText("10.12.2026")).toBeInTheDocument();
  });

  it("toʻlovlar boʻsh holati va qarzdorlar bosqichi", async () => {
    render(<BillingScreen />);
    await userEvent.click(screen.getByRole("tab", { name: /Toʻlovlar/ }));
    expect(screen.getByText("Bu davrda toʻlov yoʻq")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("tab", { name: /Qarzdorlar/ }));
    expect(screen.getByText("Ogohlantirish")).toBeInTheDocument();
    expect(screen.getByText("13 kun")).toBeInTheDocument();
    expect(screen.getByText("24.12.2026")).toBeInTheDocument();
  });

  it("boshqaruv ruxsati bilan ogohlantirish yoʻq; ruxsatsiz — «ruxsat yoʻq»", () => {
    state.permissions = ["billing.view", "billing.manage"];
    const { unmount } = render(<BillingScreen />);
    expect(screen.queryByText(/Siz bu boʻlimni faqat koʻrasiz/)).not.toBeInTheDocument();
    unmount();
    state.permissions = ["companies.view"];
    render(<BillingScreen />);
    expect(screen.getByText(/Egasi, Sotuv va Buxgalter rollariga ochiq/)).toBeInTheDocument();
    expect(screen.queryByText("HF-2026-0412")).not.toBeInTheDocument();
  });

  it("yuklanish holati", () => {
    state.overview = undefined;
    render(<BillingScreen />);
    expect(document.querySelector("[aria-busy]")).not.toBeNull();
  });
});
