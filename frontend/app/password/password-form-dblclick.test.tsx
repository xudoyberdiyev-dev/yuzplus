import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { renderIntl } from "@/test/render";

const posts: (() => void)[] = [];

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: () => {}, push: () => {} }) }));
vi.mock("@/lib/api/client", async (orig) => {
  const real = await orig<typeof import("@/lib/api/client")>();
  return {
    ...real,
    // `me` javobi kelmaydi (forma usiz ham ishlaydi); parol soʻrovi qoʻlda yakunlanadi
    api: { ...real.api, GET: () => new Promise(() => {}), POST: () => new Promise((resolve) => posts.push(() => resolve({}))) },
    unwrap: async (p: Promise<unknown>) => p,
  };
});

const { PasswordForm } = await import("./password-form");
const { CSRF_COOKIE } = await import("@/lib/api/csrf");
document.cookie = `${CSRF_COOKIE}=test`;

describe("/password — vaqtinchalik parolni almashtirish, ikki marta bosish", () => {
  it("bitta soʻrov, «Parol saqlandi» koʻrinadi", async () => {
    const qc = new QueryClient({ defaultOptions: { mutations: { retry: false }, queries: { retry: false } } });
    renderIntl(
      <QueryClientProvider client={qc}>
        <PasswordForm />
      </QueryClientProvider>,
    );
    const user = userEvent.setup();
    await user.type(screen.getByLabelText("Joriy parol"), "Vaqtinchalik-1");
    await user.type(screen.getByLabelText("Yangi parol"), "Yangi-Parol-2027x");
    await user.type(screen.getByLabelText("Yangi parolni takrorlang"), "Yangi-Parol-2027x");
    const button = screen.getByRole("button", { name: "Parolni saqlash va davom etish" });
    act(() => {
      fireEvent.click(button);
      fireEvent.click(button);
    });
    await vi.waitFor(() => expect(posts).toHaveLength(1));
    await new Promise((r) => setTimeout(r, 20));
    expect(posts, "ikkinchi bosish yangi soʻrov yubormaydi").toHaveLength(1);
    await act(async () => posts[0]!());
    expect(await screen.findByText("Parol saqlandi")).toBeTruthy();
  });
});
