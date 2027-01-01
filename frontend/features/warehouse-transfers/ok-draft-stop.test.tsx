import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api/errors";
import { renderIntl as render } from "@/test/render";
import { OkDraftForm } from "./ok-draft-form";

const { GET, PUT } = vi.hoisted(() => ({ GET: vi.fn(), PUT: vi.fn() }));

vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));
vi.mock("@/lib/api/client", async (orig) => ({
  ...(await orig<typeof import("@/lib/api/client")>()),
  api: { GET, PUT },
  unwrap: (p: Promise<unknown>) => p,
}));
vi.mock("@/features/auth/session", () => ({ ensureCsrf: () => Promise.resolve(), useMe: () => ({ data: undefined }) }));
vi.mock("@/features/auth/use-feature", async (orig) => ({
  ...(await orig<typeof import("@/features/auth/use-feature")>()),
  useExpiryShown: () => true,
}));
vi.mock("@/features/organization/api", async (orig) => ({
  ...(await orig<typeof import("@/features/organization/api")>()),
  useBranchList: () => ({ data: [{ id: 1, name: "Toshkent" }] }),
  useWarehouses: () => ({
    data: [
      { id: 1, name: "Asosiy", branchId: 1, active: true, zones: [{ id: 11, name: "Saqlash", type: "MAIN", active: true }] },
      { id: 2, name: "Chilonzor", branchId: 1, active: true, zones: [] },
    ],
  }),
}));

const row = { batchId: 5, batchNumber: "B-1", expiryDate: "2029-01-01", productId: 3, productCode: "1", productName: "Dori" };
const doc = {
  id: 7,
  fromWarehouse: { id: 1 },
  fromZone: { id: 11 },
  toWarehouse: { id: 2 },
  note: "",
  lines: [{ batchId: 5, productId: 3, qty: 2 }],
  createdAt: "2026-12-01T05:00:00Z",
  createdBy: "Sinov",
};
const pause = () => new Promise((r) => setTimeout(r, 1100));

async function typeNote(text: string) {
  fireEvent.change(await screen.findByLabelText("Izoh"), { target: { value: text } });
}

describe("OK qoralamasi — avtosaqlashning toʻxtashi", () => {
  beforeEach(() => {
    GET.mockReset().mockResolvedValue([{ ...row, qty: 10, reserved: 0, free: 10 }]);
    PUT.mockReset();
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <OkDraftForm doc={doc} onState={() => {}} />
      </QueryClientProvider>,
    );
  });

  it("hujjat endi qoralama emas — xabar, hujjatga havola va boshqa urinish yoʻq", async () => {
    PUT.mockRejectedValue(
      new ApiError(409, { code: "transfer.ok.badStatus", detail: "Hujjat joʻnatilgan", ref: { type: "warehouse_transfer", id: 7 } }),
    );
    await screen.findByText("Dori");
    await typeNote("a");
    const link = await screen.findByRole("link", { name: "Hujjatni ochish" }, { timeout: 3000 });
    expect(link).toHaveAttribute("href", "/warehouse-transfers/7");
    expect(screen.getByText("Hujjat joʻnatilgan")).toBeInTheDocument();
    await typeNote("ab");
    await pause();
    expect(PUT).toHaveBeenCalledTimes(1);
  });

  it("oddiy xato (tarmoq) — keyingi oʻzgarishda yana saqlaydi", async () => {
    PUT.mockRejectedValueOnce(new TypeError("Failed to fetch")).mockResolvedValue({ id: 7, version: 1 });
    await screen.findByText("Dori");
    await typeNote("a");
    await waitFor(() => expect(PUT).toHaveBeenCalledTimes(1), { timeout: 3000 });
    await typeNote("ab");
    await waitFor(() => expect(PUT.mock.calls.length).toBeGreaterThan(1), { timeout: 3000 });
    expect(screen.queryByRole("link", { name: "Hujjatni ochish" })).toBeNull();
  });
});
