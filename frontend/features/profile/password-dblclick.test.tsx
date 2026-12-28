import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { renderIntl } from "@/test/render";

const pending: (() => void)[] = [];
const toasts: string[] = [];

vi.mock("@/lib/api/client", async (orig) => {
  const real = await orig<typeof import("@/lib/api/client")>();
  return {
    ...real,
    api: { ...real.api, POST: () => new Promise((resolve) => pending.push(() => resolve({}))) },
    unwrap: async (p: Promise<unknown>) => p,
  };
});
vi.mock("@/components/ui/toast", async (orig) => ({
  ...(await orig<typeof import("@/components/ui/toast")>()),
  toast: (o: { title: string }) => (toasts.push(o.title), 1),
}));

const { PasswordDrawer } = await import("./profile-page");
const { CSRF_COOKIE } = await import("@/lib/api/csrf");
// CSRF kukisi bor — `ensureCsrf` serverga bormaydi
document.cookie = `${CSRF_COOKIE}=test`;

describe("ERP profili — parolni almashtirish, ikki marta bosish", () => {
  it("bitta soʻrov, «Parol almashtirildi» chiqadi, panel yopiladi", async () => {
    const onClose = vi.fn();
    const qc = new QueryClient({ defaultOptions: { mutations: { retry: false } } });
    renderIntl(
      <QueryClientProvider client={qc}>
        <PasswordDrawer onClose={onClose} />
      </QueryClientProvider>,
    );
    const user = userEvent.setup();
    await user.type(screen.getByLabelText(/Joriy parol/), "Eski-parol-2026");
    await user.type(screen.getByLabelText(/Yangi parol/), "Yangi-parol-2027");
    await user.type(screen.getByLabelText(/Parol takrori/), "Yangi-parol-2027");
    const button = screen.getByRole("button", { name: "Parolni almashtirish" });
    act(() => {
      fireEvent.click(button);
      fireEvent.click(button);
    });
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    await new Promise((r) => setTimeout(r, 20));
    expect(pending, "ikkinchi bosish yangi soʻrov yubormaydi").toHaveLength(1);
    await act(async () => pending[0]!());
    await vi.waitFor(() => expect(toasts).toEqual(["Parol almashtirildi"]));
    expect(onClose).toHaveBeenCalledTimes(1);
  });
});
