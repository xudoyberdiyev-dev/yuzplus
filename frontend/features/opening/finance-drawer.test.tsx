import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { useFinOpenings, type FinDetail } from "./finance-api";
import { FinanceDrawer } from "./finance-drawer";

const calls: { method: string; path: string }[] = [];
const toasts: { tone: string; title: string }[] = [];
let postReply: () => { ok: boolean; body: unknown };

const doc = (patch: Partial<FinDetail> = {}): FinDetail => ({
  id: 5,
  number: "BQ-TSH-000005",
  kind: "CUSTOMER_DEBT",
  status: "DRAFT",
  branch: "Toshkent",
  branchId: 1,
  createdAt: "2026-12-20T05:00:00Z",
  createdBy: "Madina",
  cutoffDate: "2026-12-01",
  total: "1000.00",
  version: 1,
  lines: [{ id: 1, lineNo: 1, counterpartyId: 9, name: "Shifo-Nur Farm", amount: "1000.00" }],
  ...patch,
});

/** Har javob — serverdagidek: saqlash versiyani oshiradi, oʻtkazish holatni POSTED qiladi. */
function reply(body: unknown, ok = true) {
  return Promise.resolve({
    data: ok ? body : undefined,
    error: ok ? undefined : body,
    response: new Response(null, { status: ok ? 200 : 409 }),
  });
}

vi.mock("@/lib/api/client", async (orig) => {
  const real = await orig<typeof import("@/lib/api/client")>();
  const handle = (method: string) => (path: string) => {
    calls.push({ method, path });
    if (path === "/api/counterparties") return reply({ items: [{ id: 9, name: "Shifo-Nur Farm", tin: "300000001" }] });
    if (method === "PUT") return reply(doc({ version: 2 }));
    if (path.endsWith("/post")) {
      const r = postReply();
      return reply(r.body, r.ok);
    }
    if (method === "POST") return new Promise((r) => setTimeout(r, 20)).then(() => reply(doc()));
    // Roʻyxat (sahifadagi jadval) — tarmoqdagidek kechikib keladi.
    return new Promise((r) => setTimeout(r, 30)).then(() => reply([]));
  };
  return { ...real, api: { GET: handle("GET"), PUT: handle("PUT"), POST: handle("POST") } };
});
vi.mock("@/features/auth/session", () => ({
  ensureCsrf: () => Promise.resolve(),
  useMe: () => ({ data: { permissions: ["opening.create", "opening.finance", "opening.approve"] } }),
}));
vi.mock("@/features/payments/api", () => ({ useAccounts: () => ({ data: [] }) }));
vi.mock("@/components/ui/toast", () => ({ toast: (t: { tone: string; title: string }) => toasts.push(t) }));

/** BQ sahifasidagi roʻyxat — u ochiq turganda saqlashdan keyingi yangilash tarmoqni kutadi. */
function List() {
  useFinOpenings(1, true);
  return null;
}

function renderDrawer(id: number | null = 5, onCreated: (id: number) => void = () => {}) {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  qc.setQueryData(["opening-finance", "one", 5], doc());
  return render(
    <QueryClientProvider client={qc}>
      <List />
      <FinanceDrawer id={id} kind="CUSTOMER_DEBT" branchId={1} branchName="Toshkent" onClose={() => {}} onCreated={onCreated} />
    </QueryClientProvider>,
  );
}

const posts = () => calls.filter((c) => c.method === "POST" && c.path.endsWith("/post"));

beforeEach(() => {
  calls.length = 0;
  toasts.length = 0;
  postReply = () => ({ ok: true, body: doc({ version: 3, status: "POSTED" }) });
});

describe("BQ moliya: «Oʻtkazish» — avval saqlash, keyin oʻtkazish", () => {
  it("bitta bosish: saqlash versiyani oshiradi, lekin oʻtkazish baribir chaqiriladi", async () => {
    renderDrawer();
    await userEvent.click(screen.getByRole("button", { name: "Oʻtkazish" }));
    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(calls.findIndex((c) => c.method === "PUT")).toBeLessThan(calls.indexOf(posts()[0]));
    await waitFor(() => expect(toasts.map((t) => t.title)).toContain("Oʻtkazildi — Mijozlar qarzi jurnalga yozildi"));
  });

  it("ikki marta bosish — bitta saqlash va bitta oʻtkazish", async () => {
    renderDrawer();
    const btn = screen.getByRole("button", { name: "Oʻtkazish" });
    await userEvent.dblClick(btn);
    await waitFor(() => expect(posts()).toHaveLength(1));
    await new Promise((r) => setTimeout(r, 50));
    expect(posts()).toHaveLength(1);
    expect(calls.filter((c) => c.method === "PUT")).toHaveLength(1);
  });

  it("oʻtkazish xatosi — nima boʻlgani va nima qilish kerakligi koʻrinadi", async () => {
    postReply = () => ({ ok: false, body: { status: 409, detail: "Hujjat boshqa foydalanuvchi tomonidan oʻzgartirilgan" } });
    renderDrawer();
    await userEvent.click(screen.getByRole("button", { name: "Oʻtkazish" }));
    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(await screen.findByText(/Hujjat oʻtkazilmadi — qoralama saqlangan/)).toBeInTheDocument();
  });

  it("yangi hujjat: «Saqlash» ikki marta tez bosilsa — bitta hujjat", async () => {
    const onCreated = vi.fn();
    renderDrawer(null, onCreated);
    await userEvent.click(screen.getByRole("combobox", { name: /^1\. / }));
    await userEvent.click(await screen.findByRole("option", { name: /Shifo-Nur Farm/ }));
    await userEvent.type(screen.getAllByRole("textbox", { name: /Summa/ })[0], "1000");
    const save = screen.getByRole("button", { name: /saqlash/i });
    act(() => {
      save.click();
      save.click();
    });
    await waitFor(() => expect(onCreated).toHaveBeenCalledTimes(1));
    expect(calls.filter((c) => c.method === "POST" && c.path === "/api/opening-finance")).toHaveLength(1);
  });
});
