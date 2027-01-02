import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, screen } from "@testing-library/react";
import { useState } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl } from "@/test/render";
import type { Employee } from "./api";

/** Serverga yuborilgan soʻrovlar: har biri qoʻlda yakunlanadi (javob kechikadi — ikkinchi bosish shu orada). */
const pending: { url: string; resolve: () => void; reject: (e: unknown) => void }[] = [];
const toasts: { tone: string; title: string; description?: string }[] = [];
const EMP = { id: 7, login: "aziz.k", firstName: "Aziz", lastName: "Karimov" } as Employee;

vi.mock("@/features/auth/session", async (orig) => ({
  ...(await orig<typeof import("@/features/auth/session")>()),
  ensureCsrf: async () => {},
}));
vi.mock("@/lib/api/client", async (orig) => {
  const real = await orig<typeof import("@/lib/api/client")>();
  return {
    ...real,
    api: {
      ...real.api,
      POST: (url: string) =>
        new Promise((resolve, reject) =>
          pending.push({ url, resolve: () => resolve(url.endsWith("end-sessions") ? { ended: 2 } : EMP), reject }),
        ),
    },
    unwrap: async (p: Promise<unknown>) => p,
  };
});
vi.mock("@/components/ui/toast", async (orig) => ({
  ...(await orig<typeof import("@/components/ui/toast")>()),
  toast: (o: { tone: string; title: string; description?: string }) => (toasts.push(o), 1),
}));

const { EmployeeActionModal, useEndSessionsAction, useResetPinAction } = await import("./use-employee-action");
const { ApiError } = await import("@/lib/api/errors");

type Kind = "pin" | "sess";

function Harness({ kind }: { kind: Kind }) {
  const [open, setOpen] = useState(true);
  const opts = { open, onDone: () => setOpen(false), onClose: () => setOpen(false) };
  const pin = useResetPinAction(opts);
  const sess = useEndSessionsAction(opts);
  return <EmployeeActionModal open={open} employeeId={EMP.id} action={kind === "pin" ? pin : sess} sessions={2} />;
}

function renderHarness(kind: Kind) {
  const qc = new QueryClient({ defaultOptions: { mutations: { retry: false } } });
  return renderIntl(
    <QueryClientProvider client={qc}>
      <Harness kind={kind} />
    </QueryClientProvider>,
  );
}

const CASES = [
  {
    kind: "pin" as const,
    ok: "Tiklash",
    done: "PIN tiklandi. Xodim keyingi kirishda yangisini oʻrnatadi",
    fail: "PIN tiklanmadi",
    url: "reset-pin",
  },
  { kind: "sess" as const, ok: "Yakunlash", done: "Sessiyalar yakunlandi", fail: "Sessiyalar yakunlanmadi", url: "end-sessions" },
];

beforeEach(() => {
  pending.length = 0;
  toasts.length = 0;
});

describe.each(CASES)("Xodim kartasi — $kind oynasi", ({ kind, ok, done, fail, url }) => {
  const okButton = () => screen.getByRole("button", { name: ok });

  it("ikki marta bosish — bitta soʻrov, muvaffaqiyat xabari, oyna yopiladi", async () => {
    renderHarness(kind);
    act(() => {
      fireEvent.click(okButton());
      fireEvent.click(okButton());
    });
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    await new Promise((r) => setTimeout(r, 20));
    expect(pending, "ikkinchi bosish yangi soʻrov yubormaydi").toHaveLength(1);
    expect(pending[0]!.url).toContain(url);
    await act(async () => pending[0]!.resolve());
    await vi.waitFor(() => expect(toasts.map((x) => x.tone + ":" + x.title)).toEqual([`success:${done}`]));
    expect(screen.queryByRole("button", { name: ok })).toBeNull();
  });

  it("javob kelguncha oyna yopilsa ham xabar chiqadi", async () => {
    renderHarness(kind);
    act(() => fireEvent.click(okButton()));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    act(() => fireEvent.click(screen.getByRole("button", { name: "Bekor qilish" })));
    await act(async () => pending[0]!.resolve());
    await vi.waitFor(() => expect(toasts.map((x) => x.tone + ":" + x.title)).toEqual([`success:${done}`]));
  });

  it("sahifadan chiqib ketilsa ham xabar chiqadi", async () => {
    const { unmount } = renderHarness(kind);
    act(() => fireEvent.click(okButton()));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    unmount();
    await act(async () => pending[0]!.resolve());
    await vi.waitFor(() => expect(toasts.map((x) => x.tone + ":" + x.title)).toEqual([`success:${done}`]));
  });

  it("xato: oyna ichida, nima boʻldi + nima qilish kerak, qayta yuborsa boʻladi", async () => {
    renderHarness(kind);
    act(() => fireEvent.click(okButton()));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    await act(async () => pending[0]!.reject(new ApiError(403, { title: "Ruxsat yoʻq" } as never)));
    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain(fail);
    expect(alert.textContent).toContain("Ruxsat yoʻq");
    expect(alert.textContent).toContain("qayta bosing");
    expect(toasts).toHaveLength(0);
    act(() => fireEvent.click(okButton()));
    await vi.waitFor(() => expect(pending, "xatodan keyin qayta yuboriladi").toHaveLength(2));
  });

  it("xato, oyna yopilgan: xato xabari (danger)", async () => {
    renderHarness(kind);
    act(() => fireEvent.click(okButton()));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    act(() => fireEvent.click(screen.getByRole("button", { name: "Bekor qilish" })));
    await act(async () => pending[0]!.reject(new Error("tarmoq")));
    await vi.waitFor(() => expect(toasts.map((x) => x.tone + ":" + x.title)).toEqual([`danger:${fail}`]));
    expect(toasts[0]!.description).toContain("qayta bosing");
  });
});
