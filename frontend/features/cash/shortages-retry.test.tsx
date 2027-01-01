import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { ShortagesPage } from "./shortages-page";

const { GET, POST } = vi.hoisted(() => ({ GET: vi.fn(), POST: vi.fn() }));

vi.mock("@/lib/api/client", async (orig) => ({
  ...(await orig<typeof import("@/lib/api/client")>()),
  api: { GET, POST },
  unwrap: (p: Promise<unknown>) => p,
}));
vi.mock("@/features/auth/session", () => ({
  ensureCsrf: () => Promise.resolve(),
  useMe: () => ({ data: { id: 1, branchId: 3, allBranches: false, permissions: ["shortage.view", "cash.io", "shortage.writeOff"] } }),
}));
vi.mock("@/features/auth/use-feature", () => ({ useFeature: () => false }));
vi.mock("@/features/payments/api", () => ({
  useAccounts: () => ({ data: [{ id: 9, kind: "CASH", active: true, name: "Asosiy kassa", code: "K1" }] }),
}));

const row = {
  employeeId: 5,
  employee: "Haydovchi Sinov",
  branchId: 3,
  branch: "Toshkent",
  balance: "500.00",
  total: "500.00",
  closed: "0.00",
};
const keyOf = (call: number) => (POST.mock.calls[call]![1] as { body: { clientRequestId: string } }).body.clientRequestId;

describe("Kamomad — javob yoʻqolgandan keyin qayta bosish", () => {
  beforeEach(() => {
    GET.mockReset().mockResolvedValue({ balances: [row], entries: [] });
    POST.mockReset();
  });

  it.each([
    ["Qaytardi", "/api/shortages/repay"],
    ["Hisobdan chiqarish", "/api/shortages/write-off"],
  ])("%s: qayta bosishda kalit oʻsha, yangi oynada — yangisi; xatodan keyin qoldiq yangilanadi", async (button, url) => {
    POST.mockRejectedValueOnce(new TypeError("Failed to fetch")).mockResolvedValue({ cashOp: "KO-1" });
    const user = userEvent.setup();
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <ShortagesPage />
      </QueryClientProvider>,
    );
    const submit = async () => {
      const dialog = await screen.findByRole("dialog");
      const reason = within(dialog).queryByLabelText(/Sabab/);
      if (reason && !(reason as HTMLInputElement).value) await user.type(reason, "Kechirildi");
      await user.click(within(dialog).getByRole("button", { name: button }));
    };
    await user.click((await screen.findAllByRole("button", { name: button }))[0]!);
    const loads = GET.mock.calls.length;
    await submit();
    await waitFor(() => expect(POST).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(GET.mock.calls.length).toBeGreaterThan(loads));
    await submit();
    await waitFor(() => expect(POST).toHaveBeenCalledTimes(2));
    expect(POST.mock.calls[0]![0]).toBe(url);
    expect(keyOf(0)).toMatch(/^[0-9a-f-]{36}$/);
    expect(keyOf(1)).toBe(keyOf(0));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    await user.click((await screen.findAllByRole("button", { name: button }))[0]!);
    await submit();
    await waitFor(() => expect(POST).toHaveBeenCalledTimes(3));
    expect(keyOf(2)).not.toBe(keyOf(0));
  });
});
