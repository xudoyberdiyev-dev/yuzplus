import { QueryClient, QueryClientProvider, useQuery } from "@tanstack/react-query";
import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { OpeningDetail } from "./api";
import { OpeningDrawer } from "./opening-drawer";

const calls: { method: string; path: string; lines?: number }[] = [];
const toasts: { tone: string; title: string }[] = [];

const line = (id: number): OpeningDetail["lines"][number] => ({
  id,
  lineNo: id,
  productId: 10 + id,
  productCode: `P-${id}`,
  productName: `Dori ${id}`,
  zoneId: 3,
  zone: "Asosiy",
  zoneType: "MAIN",
  batchNumber: `B${id}`,
  expiryDate: "2028-01-01",
  expired: false,
  cost: "1000.00",
  bonus: false,
  qty: 5,
});

const doc = (patch: Partial<OpeningDetail> = {}): OpeningDetail => ({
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
  totalQty: 10,
  totalCost: "10000.00",
  lines: [line(1), line(2)],
  ...patch,
});

function reply(body: unknown) {
  return Promise.resolve({ data: body, error: undefined, response: new Response(null, { status: 200 }) });
}

vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));
vi.mock("@/lib/api/client", async (orig) => {
  const real = await orig<typeof import("@/lib/api/client")>();
  const handle = (method: string) => (path: string, init?: { body?: { lines?: unknown[] } }) => {
    calls.push({ method, path, lines: init?.body?.lines?.length });
    // Server saqlangan qatorlarni qaytaradi — qator olib tashlangan boʻlsa, ularning soni (muharrir `key`i) oʻzgaradi.
    if (method === "PUT") return reply(doc({ lines: [line(1)] }));
    if (path.endsWith("/post")) return reply(doc({ status: "POSTED", lines: [line(1)] }));
    // Roʻyxat va qoldiq soʻrovlari — tarmoqdagidek kechikib keladi.
    return new Promise((r) => setTimeout(r, 30)).then(() => reply([]));
  };
  return { ...real, api: { GET: handle("GET"), PUT: handle("PUT"), POST: handle("POST") } };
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
    useWarehouses: () => ({
      data: [{ id: 2, name: "Markaziy", branchId: 1, active: true, zones: [{ id: 3, name: "Asosiy", type: "MAIN" }] }],
    }),
    useBranchList: () => ({ data: [{ id: 1, name: "Toshkent" }] }),
    useWarehouseOptions: () => [{ value: "2", label: "Markaziy" }],
  };
});
vi.mock("@/components/ui/toast", () => ({ toast: (t: { tone: string; title: string }) => toasts.push(t) }));

/** BQ sahifasidagi roʻyxat — u ochiq turganda saqlashdan keyingi yangilash tarmoqni kutadi. */
function List() {
  useQuery({ queryKey: ["openings", "list"], queryFn: () => new Promise<never[]>((r) => setTimeout(() => r([]), 30)) });
  return null;
}

function renderDrawer() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  qc.setQueryData(["openings", "one", 7], doc());
  return render(
    <QueryClientProvider client={qc}>
      <List />
      <OpeningDrawer id={7} canEdit onClose={() => {}} onCreated={() => {}} />
    </QueryClientProvider>,
  );
}

const posts = () => calls.filter((c) => c.method === "POST" && c.path.endsWith("/post"));

beforeEach(() => {
  calls.length = 0;
  toasts.length = 0;
});

describe("BQ tovar: «Oʻtkazish» qator soni oʻzgargan qoralamada", () => {
  it("qator olib tashlanib oʻtkazilsa — saqlashdan keyin oʻtkazish baribir chaqiriladi", async () => {
    renderDrawer();
    await userEvent.click(screen.getAllByRole("button", { name: "Qatorni olib tashlash" })[1]);
    await userEvent.click(screen.getByRole("button", { name: "Oʻtkazish" }));
    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(calls.find((c) => c.method === "PUT")?.lines).toBe(1);
    await waitFor(() => expect(toasts.map((t) => t.title)).toContain("Qoldiq omborga kirdi"));
  });
});
