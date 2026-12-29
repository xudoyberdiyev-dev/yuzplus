import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, screen } from "@testing-library/react";
import { useState } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl } from "@/test/render";
import type { Employee } from "./api";

/** Serverga yuborilgan soʻrovlar: har biri qoʻlda yakunlanadi (javob kechikadi — ikkinchi bosish shu orada). */
const pending: { body: { temporaryPassword: string }; resolve: () => void; reject: (e: unknown) => void }[] = [];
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
      POST: (_url: string, init: { body: { temporaryPassword: string } }) =>
        new Promise((resolve, reject) => pending.push({ body: init.body, resolve: () => resolve(EMP), reject })),
    },
    unwrap: async (p: Promise<unknown>) => p,
  };
});
vi.mock("@/components/ui/toast", async (orig) => ({
  ...(await orig<typeof import("@/components/ui/toast")>()),
  toast: (o: { tone: string; title: string; description?: string }) => (toasts.push(o), 1),
}));

const { PasswordResetModal, usePasswordReset } = await import("./use-password-reset");
const { ApiError } = await import("@/lib/api/errors");

/** Roʻyxat/kartadagi kabi: tasdiq oynasi + kirish maʼlumotlari (parol) oynasi. */
function Harness() {
  const [open, setOpen] = useState(true);
  const [creds, setCreds] = useState<{ login: string; pw: string } | null>(null);
  const reset = usePasswordReset({
    open,
    onDone: (saved, pw) => (setOpen(false), setCreds({ login: saved.login, pw })),
    onClose: () => setOpen(false),
  });
  return (
    <>
      <PasswordResetModal open={open} employeeId={EMP.id} reset={reset} />
      {creds ? <output data-testid="creds">{`${creds.login} ${creds.pw}`}</output> : null}
    </>
  );
}

function renderHarness() {
  const qc = new QueryClient({ defaultOptions: { mutations: { retry: false } } });
  const view = renderIntl(
    <QueryClientProvider client={qc}>
      <Harness />
    </QueryClientProvider>,
  );
  return { qc, ...view };
}

const createButton = () => screen.getByRole("button", { name: "Yaratish" });

beforeEach(() => {
  pending.length = 0;
  toasts.length = 0;
});

describe("Xodim paroli — yangi parol yaratish, ikki marta bosish", () => {
  it("bitta soʻrov; yuborilgan parolning oʻzi koʻrsatiladi; keshda parol qolmaydi", async () => {
    const { qc } = renderHarness();
    act(() => {
      fireEvent.click(createButton());
      fireEvent.click(createButton());
    });
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    await new Promise((r) => setTimeout(r, 20));
    expect(pending, "ikkinchi bosish yangi soʻrov yubormaydi").toHaveLength(1);
    const sent = pending[0]!.body.temporaryPassword;
    await act(async () => pending[0]!.resolve());
    expect((await screen.findByTestId("creds")).textContent).toBe(`aziz.k ${sent}`);
    // Oyna yopilgach mutatsiya keshida vaqtinchalik parol yoʻq
    await vi.waitFor(() =>
      expect(
        JSON.stringify(
          qc
            .getMutationCache()
            .getAll()
            .map((m) => m.state.variables),
        ),
        "parol keshda qolmasin",
      ).not.toContain(sent),
    );
  });

  it("javob kelguncha oyna yopilsa ham parol oynasi chiqadi", async () => {
    renderHarness();
    act(() => fireEvent.click(createButton()));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    act(() => fireEvent.click(screen.getByRole("button", { name: "Bekor qilish" })));
    await act(async () => pending[0]!.resolve());
    expect((await screen.findByTestId("creds")).textContent).toBe(`aziz.k ${pending[0]!.body.temporaryPassword}`);
  });

  it("sahifadan chiqib ketilsa — «yangi parol yaratildi» xabari (parolsiz)", async () => {
    const { unmount } = renderHarness();
    act(() => fireEvent.click(createButton()));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    unmount();
    await act(async () => pending[0]!.resolve());
    await vi.waitFor(() => expect(toasts.map((x) => x.tone + ":" + x.title)).toEqual(["success:Aziz Karimov: yangi parol yaratildi"]));
    expect(toasts[0]!.description).not.toContain(pending[0]!.body.temporaryPassword);
  });

  it("xato: oyna ochiq, nima boʻldi + nima qilish kerak, qayta yuborsa boʻladi", async () => {
    renderHarness();
    act(() => fireEvent.click(createButton()));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    await act(async () => pending[0]!.reject(new ApiError(403, { title: "Ruxsat yoʻq" } as never)));
    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("Yangi parol yaratilmadi");
    expect(alert.textContent).toContain("Ruxsat yoʻq");
    expect(alert.textContent).toContain("qayta bosing");
    act(() => fireEvent.click(createButton()));
    await vi.waitFor(() => expect(pending, "xatodan keyin qayta yuboriladi").toHaveLength(2));
    await act(async () => pending[1]!.resolve());
    expect((await screen.findByTestId("creds")).textContent).toBe(`aziz.k ${pending[1]!.body.temporaryPassword}`);
  });

  it("xato, oyna yopilgan: xato xabari (danger)", async () => {
    renderHarness();
    act(() => fireEvent.click(createButton()));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    act(() => fireEvent.click(screen.getByRole("button", { name: "Bekor qilish" })));
    await act(async () => pending[0]!.reject(new Error("tarmoq")));
    await vi.waitFor(() => expect(toasts.map((x) => x.tone + ":" + x.title)).toEqual(["danger:Yangi parol yaratilmadi"]));
    expect(toasts[0]!.description).toContain("qayta bosing");
  });
});
