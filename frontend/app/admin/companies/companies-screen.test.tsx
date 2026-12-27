import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { CompanyRow } from "@/features/platform/api";
import { CompaniesScreen } from "./companies-screen";

const state: { permissions: string[]; tariffsEnabled: boolean[] } = { permissions: [], tariffsEnabled: [] };

const sortCalls: unknown[] = [];
vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));

const rows: CompanyRow[] = [
  {
    id: 1,
    name: "Asosiy kompaniya",
    industry: "PHARMA",
    status: "ACTIVE",
    createdAt: "2026-01-10T05:00:00Z",
    employees: 40,
    tariff: "CORPORATE",
  },
  {
    id: 7,
    name: "Shifo-Nur Farm",
    tin: "305482917",
    industry: "PHARMA",
    status: "ACTIVE",
    createdAt: "2026-03-30T05:00:00Z",
    employees: 18,
    branches: 3,
    tariff: "BUSINESS",
    paymentOverdueDays: 12,
  },
];

vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "xodim", permissions: state.permissions } }),
    useCompanies: (_enabled: boolean, sort?: unknown) => {
      sortCalls.push(sort ?? null);
      return { isSuccess: true, isError: false, data: { companies: rows, secondLayer: true } };
    },
    useTariffs: (enabled: boolean) => {
      state.tariffsEnabled.push(enabled);
      return {
        isPending: !enabled,
        isError: false,
        data: enabled ? [{ code: "BUSINESS", name: "Biznes", maxBranches: 5, maxUsers: 30 }] : undefined,
      };
    },
    useCompanyStatus: () => ({ isPending: false, mutate: vi.fn() }),
  };
});

describe("SA1 kompaniyalar roʻyxati: rol ruxsatlari boʻyicha tugmalar", () => {
  beforeEach(() => {
    state.permissions = [];
    state.tariffsEnabled = [];
  });

  it("Egasi (barcha ruxsatlar) — Excel, tariflar va «⋯» menyusida «Toʻxtatish» (asosiy kompaniyadan tashqari)", async () => {
    state.permissions = ["companies.view", "companies.export", "companies.suspend", "tariffs.view"];
    render(<CompaniesScreen />);
    expect(screen.getByText("Excel’ga yuklab olish")).toBeInTheDocument();
    expect(state.tariffsEnabled).toContain(true);
    const menus = screen.getAllByRole("button", { name: "Amallar" });
    expect(menus).toHaveLength(2);
    await userEvent.click(menus[0]);
    expect(screen.queryByRole("menuitem", { name: /Toʻxtatish/ })).not.toBeInTheDocument();
    await userEvent.keyboard("{Escape}");
    await userEvent.click(menus[1]);
    expect(screen.getByRole("menuitem", { name: /Kartani ochish/ })).toBeInTheDocument();
    expect(screen.getByRole("menuitem", { name: /Toʻxtatish/ })).toBeInTheDocument();
  });

  it("companies.export yoʻq — Excel tugmasi yoʻq", () => {
    state.permissions = ["companies.view", "companies.suspend"];
    render(<CompaniesScreen />);
    expect(screen.queryByText("Excel’ga yuklab olish")).not.toBeInTheDocument();
  });

  it("tariffs.view yoʻq — tariflar soʻralmaydi", () => {
    state.permissions = ["companies.view"];
    render(<CompaniesScreen />);
    expect(state.tariffsEnabled.length).toBeGreaterThan(0);
    expect(state.tariffsEnabled).not.toContain(true);
  });

  it("companies.suspend yoʻq (Qoʻllab-quvvatlash, Sotuv) — «Toʻxtatish»/«Yoqish» yoʻq", async () => {
    state.permissions = ["companies.view", "companies.export", "tariffs.view"];
    render(<CompaniesScreen />);
    await userEvent.click(screen.getAllByRole("button", { name: "Amallar" })[1]);
    expect(screen.getByRole("menuitem", { name: /Kartani ochish/ })).toBeInTheDocument();
    expect(screen.queryByRole("menuitem", { name: /Toʻxtatish/ })).not.toBeInTheDocument();
    expect(screen.queryByRole("menuitem", { name: /Yoqish/ })).not.toBeInTheDocument();
  });
});

describe("SA-KARKAS: ustki qidiruvdan kelgan ?q=", () => {
  it("boshlangʻich qidiruv roʻyxatni filtrlaydi", () => {
    state.permissions = ["companies.view"];
    render(<CompaniesScreen initialQuery="Shifo" />);
    expect(screen.getByText("Shifo-Nur Farm")).toBeInTheDocument();
    expect(screen.queryByText("Asosiy kompaniya")).not.toBeInTheDocument();
  });

  it("dizayndagi ustunlar, holat tablari va «Toʻlov kutilmoqda» belgisi", () => {
    state.permissions = ["companies.view", "tariffs.view", "billing.view"];
    render(<CompaniesScreen />);
    for (const col of ["Nomi", "STIR", "Foydalanuvchilar", "Keyingi toʻlov"])
      expect(screen.getByRole("columnheader", { name: col })).toBeInTheDocument();
    expect(screen.getByRole("tab", { name: /Barchasi/ })).toBeInTheDocument();
    expect(screen.getByRole("tab", { name: /Toʻlov kutilmoqda/ })).toBeInTheDocument();
    expect(screen.getByText("12 kun kechikdi")).toBeInTheDocument();
    expect(screen.getByText("305482917")).toBeInTheDocument();
  });

  it("«Soha» ustuni standart yashirin, «Ustunlar» menyusi va sahifalash bor", () => {
    state.permissions = ["companies.view"];
    render(<CompaniesScreen />);
    expect(screen.queryByRole("columnheader", { name: "Soha" })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Ustunlar/ })).toBeInTheDocument();
    expect(document.body.textContent).toMatch(/1.2\s*\/\s*2|1–2/);
  });

  it("billing.view yoʻq — «Toʻlov kutilmoqda» tabi koʻrinmaydi", () => {
    state.permissions = ["companies.view"];
    render(<CompaniesScreen />);
    expect(screen.getByRole("tab", { name: /Barchasi/ })).toBeInTheDocument();
    expect(screen.queryByRole("tab", { name: /Toʻlov kutilmoqda/ })).not.toBeInTheDocument();
  });

  it("nom bir qatorda: sigʻmasa qisqartiriladi, toʻliq nomi title’da", () => {
    state.permissions = ["companies.view"];
    render(<CompaniesScreen />);
    expect(screen.getByRole("link", { name: "Shifo-Nur Farm" })).toHaveAttribute("title", "Shifo-Nur Farm");
  });

  it("«Filtr qoʻshish» → Tarif: roʻyxat qisqaradi, chip × bilan olinadi", async () => {
    state.permissions = ["companies.view", "tariffs.view"];
    render(<CompaniesScreen />);
    await userEvent.click(screen.getByRole("button", { name: "Filtr qoʻshish" }));
    await userEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Tarif" }));
    await userEvent.click(screen.getByRole("radio", { name: "Biznes" }));
    expect(screen.queryByText("Asosiy kompaniya")).not.toBeInTheDocument();
    expect(screen.getByTestId("applied-filters")).toHaveTextContent("Tarif:Biznes");
    await userEvent.click(screen.getByRole("button", { name: "Tarif filtrini olib tashlash" }));
    expect(screen.getByText("Asosiy kompaniya")).toBeInTheDocument();
  });

  it("tariffs.view yoʻq — «Tarif» filtri taklif qilinmaydi", async () => {
    state.permissions = ["companies.view"];
    render(<CompaniesScreen />);
    await userEvent.click(screen.getByRole("button", { name: "Filtr qoʻshish" }));
    const menu = screen.getByRole("dialog");
    expect(within(menu).getByRole("button", { name: "Soha" })).toBeInTheDocument();
    expect(within(menu).queryByRole("button", { name: "Tarif" })).not.toBeInTheDocument();
  });

  it("ustun sarlavhasi bosilsa — serverdan saralangan roʻyxat soʻraladi (oʻsish → kamayish → standart)", async () => {
    state.permissions = ["companies.view"];
    render(<CompaniesScreen />);
    const header = screen.getByRole("columnheader", { name: "Nomi" });
    expect(header).toHaveAttribute("aria-sort", "none");
    await userEvent.click(within(header).getByRole("button", { name: "Nomi" }));
    expect(sortCalls.at(-1)).toEqual({ key: "name", dir: "asc" });
    expect(header).toHaveAttribute("aria-sort", "ascending");
    await userEvent.click(within(header).getByRole("button", { name: "Nomi" }));
    expect(sortCalls.at(-1)).toEqual({ key: "name", dir: "desc" });
    await userEvent.click(within(header).getByRole("button", { name: "Nomi" }));
    expect(sortCalls.at(-1)).toBeNull();
    expect(within(screen.getByRole("columnheader", { name: "Keyingi toʻlov" })).queryByRole("button")).toBeNull();
  });
});
