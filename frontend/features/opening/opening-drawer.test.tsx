import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { configure, fireEvent, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl } from "@/test/render";
import { OpeningDocPage } from "./opening-drawer";

configure({ asyncUtilTimeout: 5000 });
vi.setConfig({ testTimeout: 20_000 });

const h = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
}));

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
  usePathname: () => "/opening/goods/5",
  useSearchParams: () => new URLSearchParams(),
}));
vi.mock("@/components/ui/toast", () => ({ toast: vi.fn() }));
vi.mock("@/features/auth/session", () => ({
  ensureCsrf: () => Promise.resolve(),
  useMe: () => ({
    data: {
      permissions: ["opening.list", "opening.view", "opening.create", "opening.goods", "opening.approve"],
      features: [],
      modules: undefined,
    },
  }),
  useScopeBranchId: () => null,
}));
vi.mock("@/features/qty/use-qty-scale", async (orig) => ({
  ...(await orig<typeof import("@/features/qty/use-qty-scale")>()),
  useQtyScale: () => ({ of: () => 0, unit: () => "dona", ready: true, error: false, retry: () => undefined }),
}));
const WAREHOUSE = {
  id: 3,
  branchId: 1,
  name: "Zz ombor B",
  kind: "MAIN",
  active: true,
  zones: [{ id: 31, name: "Asosiy", type: "MAIN", active: true, sellable: true }],
};
vi.mock("@/features/organization/api", async (orig) => {
  const o = await orig<typeof import("@/features/organization/api")>();
  return {
    ...o,
    useWarehouses: () => ({ data: [WAREHOUSE] }),
    useBranchList: () => ({ data: [{ id: 1, name: "Zz filial" }] }),
    useWarehouseOptions: (list: { id: number; name: string; branchId: number }[]) =>
      o.warehouseOptions(list, [{ id: 1, name: "Zz filial" }]),
  };
});
vi.mock("@/lib/api/client", async () => ({
  ApiError: (await import("@/lib/api/errors")).ApiError,
  api: { GET: h.get, POST: h.post, PUT: h.put },
  unwrap: (p: Promise<unknown>) => p,
}));

const line = (k: number, qty: number) => ({
  id: 100 + k,
  lineNo: k + 1,
  productId: 10 + k,
  productCode: `1000000${k}`,
  productName: `Zz dori ${k}`,
  zoneId: 31,
  zone: "Asosiy",
  zoneType: "MAIN",
  batchNumber: `B-${k}`,
  expiryDate: "2028-05-31",
  cost: "1000.00",
  bonus: false,
  expired: false,
  qty,
});
const docOf = (qtys: number[]) => ({
  id: 5,
  number: "BQ-ZZQ-000005",
  branchId: 1,
  warehouseId: 3,
  warehouse: "Zz ombor B",
  status: "DRAFT",
  source: "IMPORT",
  fileName: "zz13-b.xlsx",
  cutoffDate: "2026-12-01",
  createdAt: "2026-12-01T05:00:00Z",
  createdBy: "Sinov",
  expiredLines: 0,
  totalQty: qtys.reduce((s, q) => s + q, 0),
  totalCost: "0.00",
  lines: qtys.map((q, k) => line(k, q)),
});

describe("BQ hujjati — shu nom va shu qator soni bilan qayta yuklash", () => {
  beforeEach(() => {
    h.get.mockReset();
    h.post.mockReset();
    h.put.mockReset();
  });

  it("«Oʻtkazish» oxirgi yuklangan fayldagi qatorlarni saqlaydi (eski muharrir holatini emas)", async () => {
    let server = docOf([1200, 300, 50]);
    h.get.mockImplementation((url: string) => {
      if (url === "/api/opening-balances/{id}") return Promise.resolve(server);
      return Promise.resolve([]);
    });
    h.post.mockImplementation((url: string, init: { params: { query?: { apply?: boolean } } }) => {
      if (url === "/api/opening-balances/{id}/import") {
        if (init.params.query?.apply) {
          server = docOf([1201, 300, 50]); // tuzatilgan fayl: nom va qator soni oʻzgarmagan
          return Promise.resolve({ applied: true, rows: 3, errors: [] });
        }
        return Promise.resolve({ applied: false, rows: 3, errors: [] });
      }
      if (url === "/api/opening-balances/{id}/post") return Promise.resolve({ ...server, status: "POSTED" });
      return Promise.reject(new Error(url));
    });
    h.put.mockImplementation((_url: string, init: { body: { lines: { qty: number }[] } }) => {
      server = { ...server, lines: server.lines.map((l, k) => ({ ...l, qty: init.body.lines[k].qty })) };
      return Promise.resolve(server);
    });

    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    renderIntl(
      <QueryClientProvider client={qc}>
        <OpeningDocPage id={5} />
      </QueryClientProvider>,
    );
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: /Excelʼdan yuklash/ }));
    const dialog = await screen.findByRole("dialog");
    const input = dialog.querySelector<HTMLInputElement>('input[type="file"]')!;
    fireEvent.change(input, { target: { files: [new File(["x"], "zz13-b.xlsx")] } });
    await user.click(within(dialog).getByRole("button", { name: "Faylni tekshirish" }));
    await user.click(await within(dialog).findByRole("button", { name: "3 ta qatorni yuklash" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    await user.click(screen.getAllByRole("button", { name: "Oʻtkazish" })[0]);
    await waitFor(() => expect(h.put).toHaveBeenCalledTimes(1));
    const sent = (h.put.mock.calls[0][1] as { body: { lines: { qty: number }[] } }).body.lines.map((l) => l.qty);
    expect(sent).toEqual([1201, 300, 50]);
    await waitFor(() => expect(h.post).toHaveBeenCalledWith("/api/opening-balances/{id}/post", expect.anything()));
  });

  it("import qoʻllangach hujjatni yangilab boʻlmasa — dialog yopilmaydi, xato koʻrsatiladi, qayta yangilash ishlaydi", async () => {
    let server = docOf([1200, 300, 50]);
    let failGet = false;
    h.get.mockImplementation((url: string) => {
      if (url === "/api/opening-balances/{id}") return failGet ? Promise.reject(new Error("tarmoq")) : Promise.resolve(server);
      return Promise.resolve([]);
    });
    h.post.mockImplementation((url: string, init: { params: { query?: { apply?: boolean } } }) => {
      if (url === "/api/opening-balances/{id}/import") {
        if (init.params.query?.apply) {
          server = docOf([1201, 300, 50]);
          failGet = true;
          return Promise.resolve({ applied: true, rows: 3, errors: [] });
        }
        return Promise.resolve({ applied: false, rows: 3, errors: [] });
      }
      return Promise.reject(new Error(url));
    });

    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    renderIntl(
      <QueryClientProvider client={qc}>
        <OpeningDocPage id={5} />
      </QueryClientProvider>,
    );
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: /Excelʼdan yuklash/ }));
    const dialog = await screen.findByRole("dialog");
    const input = dialog.querySelector<HTMLInputElement>('input[type="file"]')!;
    fireEvent.change(input, { target: { files: [new File(["x"], "zz13-b.xlsx")] } });
    await user.click(within(dialog).getByRole("button", { name: "Faylni tekshirish" }));
    await user.click(await within(dialog).findByRole("button", { name: "3 ta qatorni yuklash" }));

    expect(await within(dialog).findByText("Fayl yuklandi, lekin hujjat yangilanmadi")).toBeTruthy();
    expect(screen.getByRole("dialog")).toBeTruthy();

    failGet = false;
    await user.click(within(dialog).getByRole("button", { name: "Qayta yangilash" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  });
});
