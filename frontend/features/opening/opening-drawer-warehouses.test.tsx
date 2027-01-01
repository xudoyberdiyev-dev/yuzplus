import { QueryClient, QueryClientProvider, useQuery } from "@tanstack/react-query";
import { act, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { OpeningDetail } from "./api";
import { OpeningDrawer } from "./opening-drawer";

/** Omborlar soʻrovi — test oʻzi tugatadi (kelishi yoki xato berishi). */
let settle: { resolve: (v: unknown) => void; reject: (e: unknown) => void };
const WAREHOUSE = { id: 2, name: "Markaziy", branchId: 1, active: true, zones: [{ id: 3, name: "Asosiy", type: "MAIN" }] };

const doc: OpeningDetail = {
  id: 7,
  number: "BQ-TSH-000007",
  status: "DRAFT",
  source: "MANUAL",
  branchId: 1,
  warehouseId: 2,
  warehouse: "Markaziy",
  createdAt: "2026-12-20T05:00:00Z",
  createdBy: "Madina",
  cutoffDate: "2026-12-01",
  expiredLines: 0,
  totalQty: 5,
  totalCost: "5000.00",
  lines: [
    {
      id: 1,
      lineNo: 1,
      productId: 11,
      productCode: "P-1",
      productName: "Dori 1",
      zoneId: 3,
      zone: "Asosiy",
      zoneType: "MAIN",
      batchNumber: "B1",
      expiryDate: "2028-01-01",
      expired: false,
      cost: "1000.00",
      bonus: false,
      qty: 5,
    },
  ],
};

vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));
vi.mock("@/lib/api/client", async (orig) => {
  const real = await orig<typeof import("@/lib/api/client")>();
  const reply = () => Promise.resolve({ data: [], error: undefined, response: new Response(null, { status: 200 }) });
  return { ...real, api: { GET: reply, PUT: reply, POST: reply } };
});
vi.mock("@/features/auth/session", () => ({
  ensureCsrf: () => Promise.resolve(),
  useMe: () => ({ data: { permissions: ["opening.create", "opening.goods", "opening.approve"], modules: undefined } }),
}));
vi.mock("@/features/qty/use-qty-scale", async (orig) => {
  const real = await orig<typeof import("@/features/qty/use-qty-scale")>();
  return { ...real, useQtyScale: () => ({ of: () => 1, unit: () => undefined, ready: true, error: false, retry: () => {} }) };
});
vi.mock("@/features/organization/api", async (orig) => {
  const real = await orig<typeof import("@/features/organization/api")>();
  return {
    ...real,
    useWarehouses: () =>
      useQuery({
        queryKey: ["warehouses-test"],
        queryFn: () => new Promise<unknown>((resolve, reject) => (settle = { resolve, reject })) as Promise<(typeof WAREHOUSE)[]>,
      }),
    useBranchList: () => ({ data: [{ id: 1, name: "Toshkent" }] }),
    useWarehouseOptions: (list: { id: number; name: string }[]) => list.map((w) => ({ value: String(w.id), label: w.name })),
  };
});
vi.mock("@/components/ui/toast", () => ({ toast: () => {} }));

function renderDrawer() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  qc.setQueryData(["openings", "one", 7], doc);
  return render(
    <QueryClientProvider client={qc}>
      <OpeningDrawer id={7} canEdit onClose={() => {}} onCreated={() => {}} />
    </QueryClientProvider>,
  );
}

const button = (name: string) => screen.getByRole("button", { name });

beforeEach(() => {
  settle = { resolve: () => {}, reject: () => {} };
});

describe("BQ tovar: omborlar roʻyxati kelguncha tugmalar oʻchiq", () => {
  it("omborlar yuklanmoqda — «Qoralamani saqlash» va «Oʻtkazish» disabled, kelgach — enabled", async () => {
    renderDrawer();
    await waitFor(() => expect(button("Oʻtkazish")).toBeDisabled());
    expect(button("Qoralamani saqlash")).toBeDisabled();
    expect(screen.queryByText("Omborni tanlang")).not.toBeInTheDocument();
    await act(async () => settle.resolve([WAREHOUSE]));
    await waitFor(() => expect(button("Oʻtkazish")).toBeEnabled());
    expect(button("Qoralamani saqlash")).toBeEnabled();
  });

  it("omborlar soʻrovi xato bersa — tugmalar oʻchiq va xato holati (qayta urinish) chiqadi", async () => {
    renderDrawer();
    await waitFor(() => expect(button("Oʻtkazish")).toBeDisabled());
    await act(async () => settle.reject(new Error("tarmoq")));
    expect(await screen.findByRole("button", { name: "Qayta urinish" })).toBeInTheDocument();
    expect(button("Oʻtkazish")).toBeDisabled();
    expect(button("Qoralamani saqlash")).toBeDisabled();
  });
});
