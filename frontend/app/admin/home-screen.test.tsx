import { screen } from "@testing-library/react";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { CompanyRow } from "@/features/platform/api";
import { HomeScreen } from "./home-screen";

const state: { permissions: string[]; companies: CompanyRow[]; billingEnabled: boolean[]; failUpcoming: boolean } = {
  permissions: [],
  companies: [],
  billingEnabled: [],
  failUpcoming: false,
};

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));

const today = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent", year: "numeric", month: "2-digit", day: "2-digit" }).format(
  new Date(),
);
const plus = (n: number) => new Date(Date.parse(`${today}T00:00:00Z`) + n * 86_400_000).toISOString().slice(0, 10);

vi.mock("@/features/platform/platform-shell", () => ({
  PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div>,
  useSupportCounts: (me: { permissions: string[] } | undefined) => {
    const enabled = Boolean(me?.permissions.includes("support.work"));
    return {
      enabled,
      counts: enabled ? { all: 2, mine: 1, unassigned: 1 } : undefined,
      query: {
        isPending: !enabled,
        isError: false,
        dataUpdatedAt: 1,
        data: enabled
          ? {
              counts: { all: 2, mine: 1, unassigned: 1 },
              tickets: [
                {
                  id: 41,
                  status: "NEW",
                  priority: "HIGH",
                  sla: "OVERDUE",
                  companyId: 7,
                  companyName: "Shifo-Nur Farm",
                  subject: "Kirish xatosi",
                },
                { id: 42, status: "WAITING", priority: "LOW", sla: "OK", companyId: 8, companyName: "Tezkor", subject: "Savol" },
              ],
            }
          : undefined,
      },
    };
  },
}));

vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({
      isSuccess: true,
      isError: false,
      data: { login: "Dilshod Karimov", role: "OWNER", permissions: state.permissions, backupCodesLeft: 10 },
    }),
    useCompanies: (enabled: boolean) => ({
      isPending: !enabled,
      isError: false,
      dataUpdatedAt: 1,
      data: enabled ? { companies: state.companies, secondLayer: true } : undefined,
    }),
    useTariffs: (enabled: boolean) => ({
      isPending: !enabled,
      isError: false,
      data: enabled ? [{ code: "BUSINESS", name: "Biznes", maxBranches: 3, maxUsers: 25 }] : undefined,
    }),
    useBillingOverview: (range: { from: string; to: string }, enabled: boolean) => {
      state.billingEnabled.push(enabled);
      const upcoming = range.to > today;
      if (upcoming && state.failUpcoming) return { isPending: false, isError: true, error: new Error("x"), refetch: vi.fn() };
      return {
        isPending: !enabled,
        isError: false,
        dataUpdatedAt: 1,
        data: enabled
          ? {
              today,
              received: range.from.endsWith("-01") && !upcoming ? "42050000.00" : "0.00",
              expected: "5000000.00",
              debt: "3150000.00",
              advance: "0.00",
              payments: [{ companyId: 7 }, { companyId: 8 }, { companyId: 7 }],
              invoices: upcoming ? [{ id: 9, companyId: 8, dueDate: plus(1), remaining: "1200000.00", status: "ISSUED" }] : [],
              companies: [{ id: 8, name: "Dasturxon Ulgurji" }],
            }
          : undefined,
      };
    },
    useBillingDebtors: (enabled: boolean) => ({
      isPending: !enabled,
      isError: false,
      data: enabled
        ? { today, debtors: [{ companyId: 7, companyName: "Shifo-Nur Farm", daysOverdue: 12, overdueDebt: "3150000.00" }] }
        : undefined,
    }),
  };
});

const OWNER = ["home.view", "home.finance", "companies.view", "companies.create", "tariffs.view", "billing.view", "support.work"];
const rows: CompanyRow[] = [
  { id: 1, name: "Asosiy", industry: "PHARMA", status: "ACTIVE", createdAt: "2026-01-10T05:00:00Z", employees: 40, tariff: "CORPORATE" },
  {
    id: 7,
    name: "Shifo-Nur Farm",
    industry: "PHARMA",
    status: "ACTIVE",
    createdAt: "2026-03-30T05:00:00Z",
    employees: 27,
    tariff: "BUSINESS",
    paymentOverdueDays: 12,
  },
  {
    id: 8,
    name: "Poydevor Qurilish",
    industry: "BUILDING",
    status: "TRIAL",
    createdAt: `${plus(-10)}T05:00:00Z`,
    trialEndsAt: `${plus(2)}T05:00:00Z`,
    employees: 3,
    tariff: "BUSINESS",
  },
];

describe("SA-KARKAS: super admin «Bosh sahifa»", () => {
  beforeEach(() => {
    state.permissions = OWNER;
    state.companies = rows;
    state.billingEnabled = [];
    state.failUpcoming = false;
  });

  it("Egasi: Moliya va Mijozlar kartalari, «Diqqat talab qiladi», 7 kunlik toʻlovlar, sinov va murojaatlar — haqiqiy maʼlumotdan", () => {
    render(<HomeScreen />);
    expect(screen.getByRole("heading", { name: "Bosh sahifa" })).toBeInTheDocument();
    expect(screen.getByText("42 050 000,00")).toBeInTheDocument();
    expect(screen.getByText("3 ta toʻlov · 2 ta kompaniya")).toBeInTheDocument();
    expect(screen.getAllByText("3 150 000,00").length).toBeGreaterThan(0);
    expect(screen.getByText("Faol kompaniyalar")).toBeInTheDocument();
    // Diqqat: muddati oʻtgan (summa bilan), limitdan oshgan (27/25), SLA oʻtgan murojaat
    expect(screen.getByText("12 kun · 3 150 000,00 soʻm")).toBeInTheDocument();
    expect(screen.getByText("Foydalanuvchilar 27/25")).toBeInTheDocument();
    expect(screen.getByText("#41 · Kirish xatosi")).toBeInTheDocument();
    // 7 kun ichidagi toʻlov va sinov
    expect(screen.getByText("Dasturxon Ulgurji")).toBeInTheDocument();
    expect(screen.getByText("2 kun qoldi")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Kompaniya qoʻshish" })).toBeInTheDocument();
  });

  it("Qoʻllab-quvvatlash roli: moliya soʻralmaydi va koʻrinmaydi, summalar yoʻq, «Kompaniya qoʻshish» yoʻq", () => {
    state.permissions = ["home.view", "companies.view", "support.work"];
    render(<HomeScreen />);
    expect(state.billingEnabled).not.toContain(true);
    expect(screen.queryByText("Shu oydagi toʻlovlar")).not.toBeInTheDocument();
    expect(screen.queryByText("7 kun ichidagi toʻlovlar")).not.toBeInTheDocument();
    expect(screen.getByText("12 kun kechikdi")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Kompaniya qoʻshish" })).not.toBeInTheDocument();
    expect(screen.getByText("Ochiq murojaatlar")).toBeInTheDocument();
  });

  it("platforma boʻsh — boʻsh holat", () => {
    state.companies = [rows[0]];
    render(<HomeScreen />);
    expect(screen.getByText("Platformada hali kompaniya yoʻq")).toBeInTheDocument();
  });

  it("bitta blok xatosi — faqat shu blokda xato, qolganlari ishlaydi", () => {
    state.failUpcoming = true;
    render(<HomeScreen />);
    expect(screen.getByText("Faol kompaniyalar")).toBeInTheDocument();
    expect(screen.getAllByRole("button", { name: /Qayta urinish/ }).length).toBeGreaterThan(0);
  });

  it("ruxsat yoʻq (hech bir blok) — «Ruxsat yoʻq» holati", () => {
    state.permissions = ["home.view"];
    render(<HomeScreen />);
    expect(screen.getByText(/Ruxsat yoʻq/)).toBeInTheDocument();
  });
});
