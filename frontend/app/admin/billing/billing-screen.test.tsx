import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { formatMoney } from "@/lib/format";
import { renderIntl as render } from "@/test/render";
import type { BillingDebtorList, BillingOverview, BillingPayment, BillingRefundResult } from "@/features/platform/billing";
import { BillingScreen } from "./billing-screen";

const state: { permissions: string[]; overview: BillingOverview | undefined; debtors: BillingDebtorList | undefined } = {
  permissions: [],
  overview: undefined,
  debtors: undefined,
};
const calls: { pay: unknown[]; cancel: unknown[]; refund: unknown[] } = { pay: [], cancel: [], refund: [] };
let refundResult: BillingRefundResult | null = null;
const ranges: unknown[] = [];
const toasts: { tone: string; title: string; description?: string }[] = [];

vi.mock("@/components/ui/toast", () => ({ toast: (o: { tone: string; title: string; description?: string }) => toasts.push(o) }));

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "egasi", permissions: state.permissions } }),
    useBillingOverview: (range: unknown) => (ranges.push(range), { isError: false, data: state.overview, refetch: vi.fn() }),
    useBillingDebtors: () => ({ isError: false, data: state.debtors, refetch: vi.fn() }),
    useTariffs: () => ({ data: [{ code: "BUSINESS", name: "Biznes" }] }),
    useCompanies: () => ({ isPending: false, data: { companies: [{ id: 7, name: "Shifo-Nur Farm", tin: "305482917" }] } }),
    useCompanyBilling: (id: number | null) => ({
      isPending: false,
      isError: false,
      data:
        id == null
          ? undefined
          : {
              balance: "0.00",
              debt: "0.00",
              advance: "0.00",
              invoices: state.overview?.invoices ?? [],
              payments: state.overview?.payments ?? [],
            },
      refetch: vi.fn(),
    }),
    useRecordPayment: () => ({ mutate: (v: unknown) => calls.pay.push(v), isPending: false }),
    useCancelInvoice: () => ({ mutate: (v: unknown) => calls.cancel.push(v), isPending: false }),
    useRefundPayment: () => ({
      mutate: (v: unknown, o?: { onSuccess?: (r: BillingRefundResult) => void }) => {
        calls.refund.push(v);
        if (refundResult) o?.onSuccess?.(refundResult);
      },
      isPending: false,
    }),
  };
});

const overview: BillingOverview = {
  from: "2026-12-01",
  to: "2026-12-31",
  today: "2026-12-23",
  received: "1500000.00",
  expected: "1200000.00",
  debt: "3900000.00",
  advance: "300000.00",
  companies: [{ id: 7, name: "Shifo-Nur Farm" }],
  invoices: [
    {
      id: 1,
      number: "HF-2026-0412",
      companyId: 7,
      tariff: "BUSINESS",
      periodStart: "2026-12-01",
      periodEnd: "2026-12-31",
      dueDate: "2026-12-10",
      amount: "1200000.00",
      paid: "0.00",
      remaining: "1200000.00",
      status: "OVERDUE",
      createdAt: "2026-12-01T05:00:00Z",
      lines: [],
    },
  ],
  payments: [],
};

const debtors: BillingDebtorList = {
  today: "2026-12-23",
  debtors: [
    {
      companyId: 7,
      companyName: "Shifo-Nur Farm",
      companyStatus: "ACTIVE",
      debt: "1200000.00",
      overdueDebt: "1200000.00",
      oldestInvoiceId: 1,
      oldestInvoiceNumber: "HF-2026-0412",
      oldestDueDate: "2026-12-10",
      daysOverdue: 13,
      suspendOn: "2026-12-24",
      stage: "WARNING",
    },
  ],
};

const payment: BillingPayment = {
  id: 31,
  companyId: 7,
  amount: "1500000.00",
  allocated: "1200000.00",
  unallocated: "0.00",
  refunded: "300000.00",
  method: "BANK",
  source: "MANUAL",
  paidOn: "2026-12-05",
  reference: "PP-77",
  createdBy: "buxgalter",
  createdAt: "2026-12-05T06:00:00Z",
  allocations: [{ invoiceId: 1, invoiceNumber: "HF-2026-0412", amount: "1200000.00" }],
  refunds: [{ id: 2, amount: "300000.00", refundedOn: "2026-12-06", reason: "ortiqcha", createdAt: "2026-12-06T06:00:00Z" }],
};

describe("SA3-3 /admin/billing", () => {
  beforeEach(() => {
    state.permissions = ["billing.view"];
    state.overview = overview;
    state.debtors = debtors;
    ranges.length = 0;
    calls.pay = [];
    calls.cancel = [];
    calls.refund = [];
    refundResult = null;
  });

  it("KPI, hisob-fakturalar (holat), faqat koʻrish ogohlantirishi", async () => {
    render(<BillingScreen />);
    // standart tab — «Toʻlovlar» (dizayn); hisob-fakturalar ikkinchi tabda
    expect(screen.getAllByRole("tab")[0]).toHaveAttribute("aria-selected", "true");
    expect(screen.getAllByRole("tab")[0]).toHaveTextContent("Toʻlovlar");
    await userEvent.click(screen.getByRole("tab", { name: /Hisob-fakturalar/ }));
    expect(screen.getByText("Toʻlovlar va hisob-fakturalar")).toBeInTheDocument();
    expect(screen.getByText(/Siz bu boʻlimni faqat koʻrasiz/)).toBeInTheDocument();
    expect(document.body.textContent).toContain(formatMoney("3900000.00"));
    expect(screen.getByText("HF-2026-0412")).toBeInTheDocument();
    expect(screen.getByText("Shifo-Nur Farm")).toBeInTheDocument();
    expect(screen.getByText("Muddati oʻtgan")).toBeInTheDocument();
    expect(screen.getByText("10.12.2026")).toBeInTheDocument();
  });

  it("toʻlovlar boʻsh holati va qarzdorlar bosqichi", async () => {
    render(<BillingScreen />);
    expect(screen.getByText("Bu davrda toʻlov yoʻq")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("tab", { name: /Qarzdorlar/ }));
    expect(screen.getByText("Ogohlantirish")).toBeInTheDocument();
    expect(screen.getByText("13 kun")).toBeInTheDocument();
    expect(screen.getByText("24.12.2026")).toBeInTheDocument();
  });

  it("oy tanlovi: «Dekabr 2026» → boshqa yil va oy — davr shu oyga oʻtadi", async () => {
    render(<BillingScreen />);
    await userEvent.click(screen.getByRole("button", { name: "Oyni tanlash: Dekabr 2026" }));
    expect(screen.getByRole("button", { name: "Dekabr" })).toHaveAttribute("aria-pressed", "true");
    await userEvent.click(screen.getByRole("button", { name: "Keyingi yil" }));
    await userEvent.click(screen.getByRole("button", { name: "Fevral" }));
    expect(ranges.at(-1)).toEqual({ from: "2027-02-01", to: "2027-02-28" });
    expect(screen.getByRole("button", { name: "Oyni tanlash: Fevral 2027" })).toBeInTheDocument();
  });

  it("«Sana oraligʻi»: ixtiyoriy davr chip boʻlib koʻrinadi, × — butun oyga qaytadi", async () => {
    render(<BillingScreen />);
    await userEvent.click(screen.getByRole("button", { name: "Sana oraligʻi" }));
    const to = screen.getByLabelText("Oxiri");
    await userEvent.clear(to);
    await userEvent.type(to, "15.12.2026");
    expect(ranges.at(-1)).toEqual({ from: "2026-12-01", to: "2026-12-15" });
    expect(screen.getByTestId("applied-filters")).toHaveTextContent("Sana:01.12.2026 – 15.12.2026");
    await userEvent.click(screen.getByRole("button", { name: "Sana filtrini olib tashlash" }));
    expect(ranges.at(-1)).toEqual({ from: "2026-12-01", to: "2026-12-31" });
  });

  it("chip filtrlari: usul va holat; natija yoʻq — tozalash; KPI oʻzgarmaydi", async () => {
    state.overview = { ...overview, payments: [payment] };
    render(<BillingScreen />);
    await userEvent.click(screen.getByRole("button", { name: "Usul" }));
    await userEvent.click(screen.getByRole("checkbox", { name: "Naqd" }));
    expect(screen.queryByText("PP-77")).not.toBeInTheDocument();
    expect(screen.getByTestId("billing-narrowed")).toHaveTextContent("Koʻrsatilgan: 0 / 1 · Summalar va Excel — butun davr boʻyicha");
    expect(document.body.textContent).toContain(formatMoney("1500000.00"));
    await userEvent.click(screen.getByRole("checkbox", { name: "Bank oʻtkazmasi" }));
    expect(screen.getByText("PP-77")).toBeInTheDocument();
    // hisob-fakturalar tabida usul filtri taʼsir qilmaydi
    await userEvent.click(screen.getByRole("tab", { name: /Hisob-fakturalar/ }));
    expect(screen.getByText("HF-2026-0412")).toBeInTheDocument();
    expect(screen.queryByTestId("applied-filters")).not.toBeInTheDocument();
    expect(screen.queryByTestId("billing-narrowed")).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Holat" }));
    await userEvent.click(screen.getByRole("checkbox", { name: "Toʻlangan" }));
    expect(screen.queryByText("HF-2026-0412")).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Filtrlarni tozalash" }));
    expect(screen.getByText("HF-2026-0412")).toBeInTheDocument();
  });

  it("tanlangan kompaniya boshqa oyda javobda boʻlmasa ham nomi bilan qoladi", async () => {
    const { rerender } = render(<BillingScreen />);
    await userEvent.click(screen.getByRole("button", { name: "Kompaniya" }));
    await userEvent.click(screen.getByRole("radio", { name: "Shifo-Nur Farm" }));
    state.overview = { ...overview, companies: [{ id: 8, name: "Ziyo Farm" }], invoices: [] };
    rerender(<BillingScreen />);
    expect(screen.getByTestId("applied-filters")).toHaveTextContent("Kompaniya:Shifo-Nur Farm");
    expect(document.body.textContent).not.toContain("#7");
    await userEvent.click(screen.getByRole("button", { name: "Kompaniya" }));
    expect(screen.getByRole("radio", { name: "Shifo-Nur Farm" })).toHaveAttribute("aria-checked", "true");
    expect(screen.getByRole("radio", { name: "Ziyo Farm" })).toBeInTheDocument();
  });

  it("boshqaruv ruxsati bilan ogohlantirish yoʻq; ruxsatsiz — «ruxsat yoʻq»", () => {
    state.permissions = ["billing.view", "billing.manage"];
    const { unmount } = render(<BillingScreen />);
    expect(screen.queryByText(/Siz bu boʻlimni faqat koʻrasiz/)).not.toBeInTheDocument();
    unmount();
    state.permissions = ["companies.view"];
    render(<BillingScreen />);
    expect(screen.getByText(/Egasi, Sotuv va Buxgalter rollariga ochiq/)).toBeInTheDocument();
    expect(screen.queryByText("HF-2026-0412")).not.toBeInTheDocument();
  });

  it("yuklanish holati", () => {
    state.overview = undefined;
    render(<BillingScreen />);
    expect(document.querySelector("[aria-busy]")).not.toBeNull();
  });

  it("Sotuv (faqat koʻrish): eksport bor, «Toʻlovni qoʻlda kiritish» va «Bekor qilish» yoʻq; «tez kunda» belgisi", async () => {
    render(<BillingScreen />);
    expect(screen.getByRole("button", { name: /Excelga eksport/ })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Toʻlovni qoʻlda kiritish/ })).not.toBeInTheDocument();
    expect(screen.getByTestId("billing-soon")).toHaveTextContent("Tez kunda");
    await userEvent.click(screen.getByRole("tab", { name: /Hisob-fakturalar/ }));
    await userEvent.click(screen.getByText("HF-2026-0412"));
    expect(screen.getByTestId("invoice-drawer")).toBeInTheDocument();
    // tarif nomi (kod emas)
    expect(screen.getByTestId("invoice-drawer")).toHaveTextContent("Biznes");
    expect(screen.getByTestId("invoice-drawer")).not.toHaveTextContent("BUSINESS");
    expect(screen.queryByRole("button", { name: "Bekor qilish" })).not.toBeInTheDocument();
  });

  it("eksport: davr boʻyicha fetch; xato fayl boʻlib yuklanmaydi — toast", async () => {
    toasts.length = 0;
    const fetchMock = vi.fn(
      async () =>
        new Response(JSON.stringify({ status: 400, detail: "Oraliq 366 kundan oshmasin. Davrni qisqartiring." }), {
          status: 400,
          headers: { "Content-Type": "application/problem+json" },
        }),
    );
    vi.stubGlobal("fetch", fetchMock);
    const created = vi.fn();
    vi.stubGlobal("URL", Object.assign(URL, { createObjectURL: created, revokeObjectURL: vi.fn() }));
    render(<BillingScreen />);
    await userEvent.click(screen.getByRole("button", { name: /Excelga eksport/ }));
    expect(fetchMock).toHaveBeenCalledWith("/api/platform/billing/export?from=2026-12-01&to=2026-12-31", { credentials: "same-origin" });
    expect(created).not.toHaveBeenCalled();
    expect(toasts.at(-1)?.tone).toBe("danger");
    expect(toasts.at(-1)?.title).toBe("Eksport yuklab olinmadi");
    expect(toasts.at(-1)?.description).toContain("366 kundan");
    vi.unstubAllGlobals();
  });

  it("toʻlov oynasi: boʻsh forma yuborilmaydi (xatolar), toʻldirilgani yuboriladi", async () => {
    state.permissions = ["billing.view", "billing.manage"];
    const user = userEvent.setup();
    render(<BillingScreen />);
    await user.click(screen.getByRole("button", { name: /Toʻlovni qoʻlda kiritish/ }));
    const dialog = screen.getByTestId("payment-dialog");
    await user.click(screen.getByRole("combobox", { name: /Usul/ }));
    expect(screen.getByRole("option", { name: /Payme.*Tez kunda/ })).toHaveAttribute("aria-disabled", "true");
    await user.keyboard("{Escape}");
    await user.click(screen.getByRole("button", { name: "Toʻlovni kiritish" }));
    expect(calls.pay).toHaveLength(0);
    expect(dialog).toHaveTextContent("Kompaniya tanlanmagan");
    expect(dialog).toHaveTextContent("Summa kiritilmagan");
    await user.click(screen.getByRole("combobox", { name: /Kompaniya/ }));
    await user.click(screen.getByRole("option", { name: /Shifo-Nur Farm/ }));
    await user.type(screen.getByLabelText(/^Summa/), "1200000");
    await user.tab();
    await user.click(screen.getByRole("button", { name: "Toʻlovni kiritish" }));
    expect(calls.pay).toEqual([
      {
        companyId: 7,
        body: { amount: "1200000.00", method: "BANK", paidOn: "2026-12-23", reference: undefined, note: undefined, invoiceId: undefined },
      },
    ]);
  });

  it("hisob-faktura paneli: tarkib va taqsimot; bekor qilish sababsiz yuborilmaydi", async () => {
    state.permissions = ["billing.view", "billing.manage"];
    state.overview = { ...overview, payments: [payment] };
    const user = userEvent.setup();
    render(<BillingScreen />);
    await user.click(screen.getByRole("tab", { name: /Hisob-fakturalar/ }));
    await user.click(screen.getByText("HF-2026-0412"));
    expect(screen.getByTestId("invoice-payments")).toHaveTextContent("PP-77");
    await user.click(screen.getByRole("button", { name: "Bekor qilish" }));
    const dialog = screen.getByTestId("cancel-dialog");
    const confirm = screen.getAllByRole("button", { name: "Bekor qilish" }).at(-1)!;
    await user.click(confirm);
    expect(calls.cancel).toHaveLength(0);
    expect(dialog).toHaveTextContent("Sababni yozing");
    await user.type(screen.getByLabelText(/Sabab/), "davr xato");
    await user.click(confirm);
    expect(calls.cancel).toEqual([{ id: 1, reason: "davr xato" }]);
  });

  it("toʻlovni qaytarish: summa chegarasi, sabab majburiy, qayta ochilgan hisob-faktura ogohlantirishi", async () => {
    state.permissions = ["billing.view", "billing.manage"];
    state.overview = { ...overview, payments: [payment] };
    refundResult = {
      payment: { ...payment, refunded: "1500000.00" },
      reopenedInvoices: [{ id: 1, number: "HF-2026-0412", dueDate: "2026-12-10", remaining: "1200000.00", daysOverdue: 13 }],
      suspendNotBefore: "2027-01-06",
    };
    const user = userEvent.setup();
    render(<BillingScreen />);
    await user.click(screen.getByRole("tab", { name: /Toʻlovlar/ }));
    await user.click(screen.getByText("PP-77"));
    expect(screen.getByTestId("payment-refunds")).toHaveTextContent("ortiqcha");
    await user.click(screen.getByRole("button", { name: "Toʻlovni qaytarish" }));
    const dialog = screen.getByTestId("refund-dialog");
    const amount = screen.getByLabelText(/Qaytariladigan summa/);
    await user.clear(amount);
    await user.type(amount, "1300000");
    await user.tab();
    const confirm = screen.getAllByRole("button", { name: "Toʻlovni qaytarish" }).at(-1)!;
    await user.click(confirm);
    expect(calls.refund).toHaveLength(0);
    expect(dialog).toHaveTextContent("Summa toʻlovdan oshib ketdi");
    expect(dialog).toHaveTextContent("Sababni yozing");
    await user.clear(amount);
    await user.type(amount, "1200000");
    await user.tab();
    await user.type(screen.getByLabelText(/Sabab/), "shartnoma qisqardi");
    await user.click(confirm);
    expect(calls.refund).toEqual([{ id: 31, amount: "1200000.00", reason: "shartnoma qisqardi" }]);
    expect(screen.getByText("Hisob-faktura qayta ochildi")).toBeInTheDocument();
    expect(document.body.textContent).toContain("06.01.2027");
  });
});
