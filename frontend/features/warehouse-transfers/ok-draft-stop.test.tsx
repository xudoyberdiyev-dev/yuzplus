import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, renderHook, screen, waitFor, within } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api/errors";
import type { ZoneTransferDetail } from "@/features/zone-transfers/api";
import { NewZoneTransferPage } from "@/features/zone-transfers/zk-new-page";
import { renderIntl as render } from "@/test/render";
import type { ReactNode } from "react";
import { useSendBranchSale } from "@/features/branch-sales/api";
import { useSubmitZoneTransfer } from "@/features/zone-transfers/api";
import { useSendWarehouseTransfer } from "./api";
import { OkDraftForm } from "./ok-draft-form";

const { GET, PUT, POST } = vi.hoisted(() => ({ GET: vi.fn(), PUT: vi.fn(), POST: vi.fn() }));

vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));
vi.mock("@/lib/api/client", async (orig) => ({
  ...(await orig<typeof import("@/lib/api/client")>()),
  api: { GET, PUT, POST },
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
      {
        id: 1,
        name: "Asosiy",
        branchId: 1,
        active: true,
        zones: [
          { id: 11, name: "Saqlash", type: "MAIN", active: true },
          { id: 12, name: "Seyf", type: "SAFE", active: true },
        ],
      },
      { id: 2, name: "Chilonzor", branchId: 1, active: true, zones: [] },
    ],
  }),
}));

const row = { batchId: 5, batchNumber: "B-1", expiryDate: "2029-01-01", productId: 3, productCode: "1", productName: "Dori" };
const doc = {
  id: 7,
  version: 4,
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

const ui = (client: QueryClient, d: typeof doc, kind: "OK" | "FS" = "OK") => (
  <QueryClientProvider client={client}>
    <OkDraftForm doc={d} onState={() => {}} kind={kind} />
  </QueryClientProvider>
);
const newClient = () => new QueryClient({ defaultOptions: { queries: { retry: false } } });
const sentVersions = () => PUT.mock.calls.map((c) => (c[1] as { body: { expectedVersion?: number } }).body.expectedVersion);

describe("qoralama versiyasi — hamkasb tahriri jimgina bosilmaydi", () => {
  beforeEach(() => {
    POST.mockReset();
    GET.mockReset().mockImplementation((url: string) =>
      Promise.resolve(
        url.endsWith("zone-stock")
          ? [{ ...row, qty: 10, reserved: 0, free: 10 }]
          : [{ id: 2, name: "Chilonzor", branch: { id: 2, code: "SAM", name: "Samarqand" } }],
      ),
    );
    PUT.mockReset();
  });

  it.each(["OK", "FS"] as const)("%s: ochilgandagi versiya yuboriladi, keyingisida — javobdagisi", async (kind) => {
    PUT.mockResolvedValueOnce({ id: 7, version: 5 }).mockResolvedValue({ id: 7, version: 6 });
    render(ui(newClient(), doc, kind));
    await screen.findByText("Dori");
    await typeNote("a");
    await waitFor(() => expect(sentVersions()).toEqual([4]), { timeout: 3000 });
    await typeNote("ab");
    await waitFor(() => expect(sentVersions()).toEqual([4, 5]), { timeout: 3000 });
  });

  it("ZK: ochilgandagi versiya yuboriladi, keyingisida — javobdagisi", async () => {
    PUT.mockResolvedValueOnce({ id: 7, version: 5 }).mockResolvedValue({ id: 7, version: 6 });
    const zk = {
      id: 7,
      number: "ZK-TSH-000007",
      version: 4,
      status: "DRAFT",
      warehouseId: 1,
      from: { id: 11, name: "Saqlash", type: "MAIN" },
      to: { id: 12, name: "Seyf", type: "SAFE" },
      note: "",
      lines: doc.lines,
      createdAt: doc.createdAt,
      createdBy: doc.createdBy,
    } as unknown as ZoneTransferDetail;
    render(
      <QueryClientProvider client={newClient()}>
        <NewZoneTransferPage doc={zk} />
      </QueryClientProvider>,
    );
    await screen.findByText("Dori");
    await typeNote("a");
    await waitFor(() => expect(sentVersions()).toEqual([4]), { timeout: 3000 });
    await typeNote("ab");
    await waitFor(() => expect(sentVersions()).toEqual([4, 5]), { timeout: 3000 });
  });

  it("forma sahifa bilan umumiy versiyani yangilaydi (joʻnatish shu versiya bilan ketadi)", async () => {
    PUT.mockResolvedValue({ id: 7, version: 5 });
    const own = { current: { version: 4 } };
    render(
      <QueryClientProvider client={newClient()}>
        <OkDraftForm doc={doc} onState={() => {}} own={own} />
      </QueryClientProvider>,
    );
    await screen.findByText("Dori");
    await typeNote("a");
    await waitFor(() => expect(own.current.version).toBe(5), { timeout: 3000 });
    expect(sentVersions()).toEqual([4]);
  });

  it("ZK: koʻchirish oxirgi saqlangan versiya bilan yuboriladi", async () => {
    PUT.mockResolvedValue({ id: 7, version: 5, status: "DRAFT" });
    POST.mockResolvedValue({ id: 7, version: 6, status: "POSTED", number: "ZK-TSH-000007" });
    const zk = {
      id: 7,
      number: "ZK-TSH-000007",
      version: 4,
      status: "DRAFT",
      warehouseId: 1,
      from: { id: 11, name: "Saqlash", type: "MAIN" },
      to: { id: 12, name: "Seyf", type: "SAFE" },
      note: "",
      lines: doc.lines,
      createdAt: doc.createdAt,
      createdBy: doc.createdBy,
    } as unknown as ZoneTransferDetail;
    render(
      <QueryClientProvider client={newClient()}>
        <NewZoneTransferPage doc={zk} />
      </QueryClientProvider>,
    );
    await screen.findByText("Dori");
    await typeNote("a");
    await waitFor(() => expect(PUT).toHaveBeenCalledTimes(1), { timeout: 3000 });
    const button = screen.getAllByRole("button", { name: "Koʻchirish" })[0]!;
    await waitFor(() => expect(button).toBeEnabled());
    fireEvent.click(button);
    fireEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Koʻchirish" }));
    await waitFor(() => expect(POST).toHaveBeenCalledTimes(1));
    expect(POST.mock.calls[0]).toEqual(["/api/zone-transfers/{id}/submit", { params: { path: { id: 7 }, query: { expectedVersion: 5 } } }]);
  });

  it("ZK: koʻchirish 409 (hamkasb oʻzgartirgan) — forma toʻxtaydi, «Hujjatni ochish», qayta bosib boʻlmaydi", async () => {
    POST.mockRejectedValue(
      new ApiError(409, { code: "draft.changedBeforeSend", detail: "Joʻnatilmadi", ref: { type: "zone_transfer", id: 7 } }),
    );
    const zk = {
      id: 7,
      number: "ZK-TSH-000007",
      version: 4,
      status: "DRAFT",
      warehouseId: 1,
      from: { id: 11, name: "Saqlash", type: "MAIN" },
      to: { id: 12, name: "Seyf", type: "SAFE" },
      note: "",
      lines: doc.lines,
      createdAt: doc.createdAt,
      createdBy: doc.createdBy,
    } as unknown as ZoneTransferDetail;
    render(
      <QueryClientProvider client={newClient()}>
        <NewZoneTransferPage doc={zk} />
      </QueryClientProvider>,
    );
    await screen.findByText("Dori");
    const button = screen.getAllByRole("button", { name: "Koʻchirish" })[0]!;
    await waitFor(() => expect(button).toBeEnabled());
    fireEvent.click(button);
    fireEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Koʻchirish" }));
    const link = await screen.findByRole("link", { name: "Hujjatni ochish" });
    expect(link).toHaveAttribute("href", "/zone-transfers/7");
    expect(screen.getAllByRole("button", { name: "Koʻchirish" })[0]).toBeDisabled();
    await typeNote("a");
    await pause();
    expect(PUT, "toʻxtagan forma eski versiya bilan saqlamaydi").not.toHaveBeenCalled();
  });

  it("OK/FS: sahifadagi joʻnatish rad etilgan (stoppedBy) — forma toʻxtaydi va havola chiqadi", async () => {
    render(
      <QueryClientProvider client={newClient()}>
        <OkDraftForm doc={doc} onState={() => {}} stoppedBy={{ id: 7, message: "Joʻnatilmadi" }} />
      </QueryClientProvider>,
    );
    await screen.findByText("Dori");
    expect(screen.getByRole("link", { name: "Hujjatni ochish" })).toHaveAttribute("href", "/warehouse-transfers/7");
    expect(screen.getByText("Joʻnatilmadi")).toBeInTheDocument();
    await typeNote("a");
    await pause();
    expect(PUT).not.toHaveBeenCalled();
  });

  it("fonda qayta yuklangan hujjat (hamkasb versiyasi) forma versiyasini almashtirmaydi — 409, avtosaqlash toʻxtaydi", async () => {
    PUT.mockRejectedValue(
      new ApiError(409, { code: "draft.changedElsewhere", detail: "Boshqa joyda", ref: { type: "warehouse_transfer", id: 7 } }),
    );
    const client = newClient();
    const { rerender } = render(ui(client, doc));
    await screen.findByText("Dori");
    rerender(ui(client, { ...doc, version: 9, note: "Hamkasb" }));
    await typeNote("a");
    expect(await screen.findByText("Boshqa joyda", undefined, { timeout: 3000 })).toBeInTheDocument();
    expect(sentVersions()).toEqual([4]);
  });
});

describe("OK qoralamasi — avtosaqlashning toʻxtashi", () => {
  beforeEach(() => {
    GET.mockReset().mockResolvedValue([{ ...row, qty: 10, reserved: 0, free: 10 }]);
    PUT.mockReset();
    render(ui(newClient(), doc));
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

describe("joʻnatish/koʻchirish — koʻrilgan versiya serverga boradi", () => {
  const wrapper = (client: QueryClient) =>
    function W({ children }: { children: ReactNode }) {
      return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
    };

  beforeEach(() => POST.mockReset());

  it.each([
    ["OK", useSendWarehouseTransfer, "/api/warehouse-transfers/{id}/send", "warehouse-transfers"],
    ["FS", useSendBranchSale, "/api/branch-sales/{id}/send", "branch-sales"],
    ["ZK", useSubmitZoneTransfer, "/api/zone-transfers/{id}/submit", "zone-transfers"],
  ] as const)("%s: expectedVersion soʻrovda; 409 — hujjat qayta oʻqiladi", async (_k, hook, url, base) => {
    const client = newClient();
    const invalidate = vi.spyOn(client, "invalidateQueries");
    POST.mockResolvedValueOnce({ id: 7, version: 6 }).mockRejectedValueOnce(
      new ApiError(409, { code: "draft.changedElsewhere", ref: { type: "x", id: 7 } }),
    );
    // Uch hook bir xil chaqiriladi — javob turi farqli, test uchun umumiy koʻrinish
    type Send = { mutateAsync: (v: { id: number; expectedVersion: number }) => Promise<unknown> };
    const { result } = renderHook(() => hook() as unknown as Send, { wrapper: wrapper(client) });
    await act(() => result.current.mutateAsync({ id: 7, expectedVersion: 5 }));
    expect(POST).toHaveBeenLastCalledWith(url, { params: { path: { id: 7 }, query: { expectedVersion: 5 } } });
    invalidate.mockClear();
    await act(() =>
      expect(result.current.mutateAsync({ id: 7, expectedVersion: 5 })).rejects.toMatchObject({ code: "draft.changedElsewhere" }),
    );
    expect(invalidate).toHaveBeenCalledWith({ queryKey: [base, "one", 7] });
  });
});

/** Aloqa yoʻq: javob biroz kutib xato bilan qaytadi (haqiqiy tarmoqdagidek — forma «saqlanmoqda» holatini koʻradi). */
const offline = () => new Promise((_, reject) => setTimeout(() => reject(new TypeError("Failed to fetch")), 50));

describe("avtosaqlash xatosi — oraliq oshib boradi", () => {
  beforeEach(() => {
    GET.mockReset().mockResolvedValue([{ ...row, qty: 10, reserved: 0, free: 10 }]);
    PUT.mockReset();
    render(ui(newClient(), doc));
  });

  it("aloqa yoʻq — 0,8 s, keyin 1,6 s: 3,3 s ichida 2 ta urinish (har 0,8 s da emas)", { timeout: 10_000 }, async () => {
    PUT.mockImplementation(offline);
    await screen.findByText("Dori");
    await typeNote("a");
    await new Promise((r) => setTimeout(r, 3300));
    expect(PUT).toHaveBeenCalledTimes(2);
  });

  it("muvaffaqiyatdan keyin oraliq yana 0,8 s", { timeout: 10_000 }, async () => {
    PUT.mockImplementationOnce(offline).mockResolvedValue({ id: 7, version: 5 });
    await screen.findByText("Dori");
    await typeNote("a");
    // 1,6 s dan keyin: javobi yoʻqolgan mazmun qayta + yangisi — ikkalasi saqlandi
    await waitFor(() => expect(PUT).toHaveBeenCalledTimes(3), { timeout: 4000 });
    await new Promise((r) => setTimeout(r, 100));
    await typeNote("ab");
    await waitFor(() => expect(PUT).toHaveBeenCalledTimes(4), { timeout: 1300 });
  });
});
