import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { AuditFilter, AuditRow } from "@/features/platform/api";
import { AuditScreen } from "./audit-screen";

const filters: AuditFilter[] = [];
let items: AuditRow[] = [];

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "egasi", permissions: ["audit.view"] } }),
    usePlatformAuditPage: (_on: boolean, _size: number, f: AuditFilter) => {
      filters.push(f);
      return { isError: false, data: { items, total: items.length }, refetch: vi.fn() };
    },
    useAuditIntegrity: () => ({ isError: false, data: undefined, refetch: vi.fn() }),
    useStaff: () => ({ isLoading: false, data: { staff: [{ accountId: 3, login: "madina", fullName: "Madina Ergasheva" }], invites: [] } }),
    useCompanies: () => ({ isLoading: false, data: { companies: [{ id: 7, name: "Shifo-Nur Farm" }] } }),
  };
});

function renderScreen() {
  return render(
    <QueryClientProvider client={new QueryClient()}>
      <AuditScreen />
    </QueryClientProvider>,
  );
}

describe("SA-KARKAS 3: audit filtr chiplari", () => {
  beforeEach(() => {
    filters.length = 0;
    items = [];
  });

  it("Xodim, Kompaniya, Harakat turi, Natija — soʻrovga oʻtadi va pastda koʻrinadi", async () => {
    renderScreen();
    await userEvent.click(screen.getByRole("button", { name: "Xodim" }));
    await userEvent.click(screen.getByRole("radio", { name: /Madina Ergasheva/ }));
    await userEvent.click(screen.getByRole("button", { name: "Kompaniya" }));
    await userEvent.click(screen.getByRole("radio", { name: "Shifo-Nur Farm" }));
    await userEvent.click(screen.getByRole("button", { name: "Harakat turi" }));
    await userEvent.click(screen.getByRole("radio", { name: "Sozlamalar" }));
    await userEvent.click(screen.getByRole("button", { name: "Natija" }));
    await userEvent.click(screen.getByRole("checkbox", { name: "Rad etildi" }));
    expect(filters.at(-1)).toMatchObject({ accountId: 3, companyId: 7, group: "settings", results: ["denied"] });
    const row = screen.getByTestId("applied-filters");
    expect(row).toHaveTextContent("Madina Ergasheva");
    expect(row).toHaveTextContent("Kompaniya:Shifo-Nur Farm");
    await userEvent.click(within(row).getByRole("button", { name: "Filtrlarni tozalash" }));
    expect(filters.at(-1)).toMatchObject({ accountId: null, companyId: null, group: null, results: [] });
  });

  it("Sana oraligʻi: «30 kun» — davr chipi, × bilan olinadi", async () => {
    renderScreen();
    await userEvent.click(screen.getByRole("button", { name: "Sana oraligʻi" }));
    await userEvent.click(screen.getByRole("button", { name: "30 kun" }));
    expect(filters.at(-1)?.from).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    expect(screen.getByTestId("applied-filters")).toHaveTextContent(/Sana:30 kun · \d\d\.\d\d\.\d{4} – \d\d\.\d\d\.\d{4}/);
    await userEvent.click(screen.getByRole("button", { name: "Sana filtrini olib tashlash" }));
    expect(filters.at(-1)).toMatchObject({ from: null, to: null });
  });

  it("jadval: IP va yaxlitlik ustuni yoʻq (yon panelda), faqat buzilgan yozuv belgilanadi", () => {
    const row = { action: "platform.supportAssign", details: "rows: 13", intact: true, ip: "10.0.0.1", occurredAt: "2026-12-27T05:00:00Z" };
    items = [
      { ...row, id: 2, result: "done" },
      { ...row, id: 1, result: "done", intact: false },
    ];
    renderScreen();
    expect(screen.queryByRole("columnheader", { name: "IP manzil" })).not.toBeInTheDocument();
    expect(screen.queryByText("10.0.0.1")).not.toBeInTheDocument();
    expect(screen.getAllByText("Murojaat masʼuli oʻzgardi")).toHaveLength(2);
    expect(screen.getAllByText("Yozuvlar: 13")).toHaveLength(2);
    expect(screen.getAllByText("Tekshiruvdan oʻtmadi")).toHaveLength(1);
  });
});
