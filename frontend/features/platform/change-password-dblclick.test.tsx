import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl } from "@/test/render";

/** Serverga yuborilgan soʻrovlar: har biri qoʻlda yakunlanadi (javob kechikadi — ikkinchi bosish shu orada). */
const pending: { resolve: () => void; reject: (e: unknown) => void }[] = [];
const toasts: { tone: string; title: string }[] = [];

vi.mock("@/features/auth/session", async (orig) => ({
  ...(await orig<typeof import("@/features/auth/session")>()),
  ensureCsrf: async () => {},
}));
vi.mock("@/lib/api/client", async (orig) => {
  const real = await orig<typeof import("@/lib/api/client")>();
  return {
    ...real,
    api: { ...real.api, POST: () => new Promise((resolve, reject) => pending.push({ resolve: () => resolve({}), reject })) },
    unwrap: async (p: Promise<unknown>) => p,
  };
});
vi.mock("@/components/ui/toast", async (orig) => ({
  ...(await orig<typeof import("@/components/ui/toast")>()),
  toast: (o: { tone: string; title: string }) => (toasts.push(o), 1),
}));

const { ChangePasswordModal } = await import("./change-password");

function wrap(ui: ReactNode, qc = new QueryClient({ defaultOptions: { mutations: { retry: false } } })) {
  return <QueryClientProvider client={qc}>{ui}</QueryClientProvider>;
}

async function fill() {
  const user = userEvent.setup();
  await user.type(screen.getByLabelText("Joriy parol"), "Eski-parol-2026");
  await user.type(screen.getByLabelText("Yangi parol"), "Yangi-parol-2027");
  await user.type(screen.getByLabelText("Parolni takrorlang"), "Yangi-parol-2027");
  await user.type(screen.getByLabelText("Kod"), "123456");
}

beforeEach(() => {
  pending.length = 0;
  toasts.length = 0;
});

describe("super admin parolini almashtirish — ikki marta bosish", () => {
  it("ikki marta bosilsa: bitta soʻrov, «Parol almashtirildi» chiqadi, oyna yopiladi", async () => {
    const onClose = vi.fn();
    renderIntl(wrap(<ChangePasswordModal open onClose={onClose} />));
    await fill();
    const button = screen.getByRole("button", { name: "Parolni almashtirish" });
    // Ikki bosish bir zumda (React qayta chizib ulgurmasdan) — dblclick kabi
    act(() => {
      fireEvent.click(button);
      fireEvent.click(button);
    });
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    await new Promise((r) => setTimeout(r, 20));
    expect(pending, "ikkinchi bosish yangi soʻrov yubormaydi").toHaveLength(1);
    await act(async () => pending[0]!.resolve());
    await vi.waitFor(() => expect(toasts).toEqual([{ tone: "success", title: "Parol almashtirildi" }]));
    expect(onClose).toHaveBeenCalled();
  });

  it("javob kelguncha oyna yopilsa ham, parol almashganini xabar qiladi", async () => {
    const onClose = vi.fn();
    renderIntl(wrap(<ChangePasswordModal open onClose={onClose} />));
    await fill();
    act(() => fireEvent.click(screen.getByRole("button", { name: "Parolni almashtirish" })));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    act(() => fireEvent.click(screen.getByRole("button", { name: "Ortga" })));
    await act(async () => pending[0]!.resolve());
    await vi.waitFor(() => expect(toasts.map((t) => t.title)).toEqual(["Parol almashtirildi"]));
  });

  it("xato boʻlsa: oyna ochiq, xato matni, kod tozalanadi, qayta yuborsa boʻladi", async () => {
    renderIntl(wrap(<ChangePasswordModal open onClose={() => {}} />));
    await fill();
    act(() => fireEvent.click(screen.getByRole("button", { name: "Parolni almashtirish" })));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    await act(async () => pending[0]!.reject(new Error("tarmoq")));
    expect(await screen.findByRole("alert")).toBeTruthy();
    expect((screen.getByLabelText("Kod") as HTMLInputElement).value).toBe("");
    await userEvent.setup().type(screen.getByLabelText("Kod"), "654321");
    act(() => fireEvent.click(screen.getByRole("button", { name: "Parolni almashtirish" })));
    await vi.waitFor(() => expect(pending).toHaveLength(2));
    expect(toasts).toEqual([]);
  });

  it("javob kelguncha oyna yopilib, xato qaytsa: yashirin oynaga matn yozilmaydi, «danger» xabari chiqadi", async () => {
    const qc = new QueryClient({ defaultOptions: { mutations: { retry: false } } });
    const view = renderIntl(wrap(<ChangePasswordModal open onClose={() => {}} />, qc));
    await fill();
    act(() => fireEvent.click(screen.getByRole("button", { name: "Parolni almashtirish" })));
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    view.rerender(wrap(<ChangePasswordModal open={false} onClose={() => {}} />, qc));
    await act(async () => pending[0]!.reject(new Error("tarmoq")));
    await vi.waitFor(() =>
      expect(toasts).toEqual([{ tone: "danger", title: "Parol almashtirilmadi. Internet aloqasini tekshirib, qayta urinib koʻring." }]),
    );
    view.rerender(wrap(<ChangePasswordModal open onClose={() => {}} />, qc));
    expect(screen.queryByRole("alert"), "qayta ochilganda eski xato yoʻq").toBeNull();
  });
});
