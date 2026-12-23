import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api/client";
import { formatMoney } from "@/lib/format";
import { renderIntl as render } from "@/test/render";
import type { AutoInvoiceStatus, BillingInvoice, BillingPayment, BillingSummary } from "./billing";
import { CompanyBilling } from "./company-billing";

const state: { summary: BillingSummary | undefined; error: unknown; auto: AutoInvoiceStatus | undefined } = {
  summary: undefined,
  error: null,
  auto: undefined,
};
const calls: { pay: unknown[]; invoice: unknown[]; billingIds: (number | null)[] } = { pay: [], invoice: [], billingIds: [] };

vi.mock("@/components/ui/toast", () => ({ toast: vi.fn() }));
vi.mock("./api", async (orig) => {
  const real = await orig<typeof import("./api")>();
  return {
    ...real,
    useCompanies: () => ({ isPending: false, data: { companies: [] } }),
    useCompanyBilling: (id: number | null) => {
      calls.billingIds.push(id);
      return { isPending: !state.summary, isError: state.error != null, error: state.error, data: state.summary, refetch: vi.fn() };
    },
    useCompanyAutoInvoice: () => ({ isError: false, data: state.auto }),
    useRecordPayment: () => ({ mutate: (v: unknown) => calls.pay.push(v), isPending: false }),
    useCreateInvoice: () => ({ mutate: (v: unknown) => calls.invoice.push(v), isPending: false }),
    useCancelInvoice: () => ({ mutate: vi.fn(), isPending: false }),
    useRefundPayment: () => ({ mutate: vi.fn(), isPending: false }),
  };
});

const invoice: BillingInvoice = {
  id: 1,
  number: "HF-2026-0412",
  companyId: 7,
  tariff: "BUSINESS",
  periodStart: "2026-11-13",
  periodEnd: "2026-12-12",
  dueDate: "2026-11-13",
  amount: "1200000.00",
  paid: "0.00",
  remaining: "1200000.00",
  status: "OVERDUE",
  createdAt: "2026-11-08T05:00:00Z",
  lines: [{ kind: "TARIFF", qty: 1, unitPrice: "1200000.00", amount: "1200000.00" }],
};

const payment: BillingPayment = {
  id: 31,
  companyId: 7,
  amount: "1500000.00",
  allocated: "1200000.00",
  unallocated: "300000.00",
  refunded: "0.00",
  method: "BANK",
  source: "MANUAL",
  paidOn: "2026-10-12",
  reference: "PP-77",
  createdAt: "2026-10-12T06:00:00Z",
  allocations: [{ invoiceId: 2, invoiceNumber: "HF-2026-0371", amount: "1200000.00" }],
  refunds: [],
};

const company = { id: 7, name: "Shifo-Nur Farm" };
const tariffName = (code: string) => (code === "BUSINESS" ? "Biznes" : code);

describe("SA3-4 kompaniya kartasi — «Obuna va toʻlovlar»", () => {
  beforeEach(() => {
    state.summary = { balance: "1200000.00", debt: "1200000.00", advance: "0.00", invoices: [invoice], payments: [payment] };
    state.error = null;
    state.auto = { enabled: true, state: "WAITING", issueOn: "2026-12-08", periodStart: "2026-12-13", periodEnd: "2027-01-12" };
    calls.pay = [];
    calls.invoice = [];
    calls.billingIds = [];
  });

  it("balans (qarz), shu kompaniyaning hisob-fakturalari va toʻlovlari; soʻrov shu kompaniya id si bilan", () => {
    render(<CompanyBilling company={company} canManage currentTariff="Biznes" tariffName={tariffName} />);
    expect(calls.billingIds.every((id) => id === 7)).toBe(true);
    expect(screen.getByTestId("kpi-balance").textContent).toContain(formatMoney("1200000.00"));
    expect(screen.getByTestId("kpi-balance")).toHaveTextContent("Kompaniya qarzi");
    expect(screen.getByTestId("kpi-next")).toHaveTextContent("08.12.2026 kuni chiqariladi");
    expect(screen.getByText("HF-2026-0412")).toBeInTheDocument();
    expect(screen.getByText("Muddati oʻtgan")).toBeInTheDocument();
    expect(screen.getByText("HF-2026-0371")).toBeInTheDocument();
    expect(screen.getByText(/Toʻlangan: 1 ta/)).toBeInTheDocument();
  });

  it("avans — manfiy balans", () => {
    state.summary = { balance: "-300000.00", debt: "0.00", advance: "300000.00", invoices: [], payments: [payment] };
    render(<CompanyBilling company={company} canManage currentTariff="Biznes" tariffName={tariffName} />);
    expect(screen.getByTestId("kpi-balance").textContent).toContain(formatMoney("300000.00"));
    expect(screen.getByTestId("kpi-balance")).toHaveTextContent("Kompaniya avansi");
    expect(screen.getByText("Hali hisob-faktura yoʻq")).toBeInTheDocument();
  });

  it("avto-faktura toʻxtagan — belgi", () => {
    state.auto = { enabled: true, state: "STALLED", issueOn: "2026-12-08", periodStart: "2026-12-13", periodEnd: "2027-01-12" };
    render(<CompanyBilling company={company} canManage currentTariff="Biznes" tariffName={tariffName} />);
    expect(screen.getByTestId("kpi-next")).toHaveTextContent("Toʻxtagan · 13.12.2026 – 12.01.2027");
  });

  it("toʻlovni qoʻlda kiritish — kompaniya oldindan tanlangan", async () => {
    render(<CompanyBilling company={company} canManage currentTariff="Biznes" tariffName={tariffName} />);
    await userEvent.click(screen.getByRole("button", { name: "Toʻlovni qoʻlda kiritish" }));
    const dialog = screen.getByTestId("payment-dialog");
    expect(within(dialog).getByTestId("payment-company")).toHaveTextContent("Shifo-Nur Farm");
    expect(within(dialog).queryByText("Kompaniyani tanlang")).not.toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText(/Summa/), "500000");
    await userEvent.click(screen.getByRole("button", { name: "Toʻlovni kiritish" }));
    expect(calls.pay).toHaveLength(1);
    expect(calls.pay[0]).toMatchObject({ companyId: 7 });
  });

  it("hisob-faktura yaratish: avto-faktura keyingi davri taklif qilinadi; muddat pastki chegarasi bloklaydi, yuqorisi — faqat maslahat", async () => {
    render(<CompanyBilling company={company} canManage currentTariff="Biznes" tariffName={tariffName} />);
    await userEvent.click(screen.getByRole("button", { name: "Hisob-faktura yaratish" }));
    const dialog = screen.getByTestId("invoice-create-dialog");
    const start = within(dialog).getByLabelText(/Davr boshi/) as HTMLInputElement;
    const due = within(dialog).getByLabelText(/Toʻlov muddati/) as HTMLInputElement;
    expect(start.value).toBe("13.12.2026");
    const submit = () => userEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Hisob-faktura yaratish" }));
    await userEvent.clear(due);
    await userEvent.type(due, "01.11.2026");
    await submit();
    expect(calls.invoice).toHaveLength(0);
    expect(dialog).toHaveTextContent("Muddat notoʻgʻri");
    await userEvent.clear(due);
    await userEvent.type(due, "20.01.2027");
    expect(dialog).toHaveTextContent("Muddat davr oxiridan kech");
    await submit();
    expect(calls.invoice).toEqual([{ companyId: 7, body: { periodStart: "2026-12-13", dueDate: "2027-01-20", note: undefined } }]);
  });

  it("yangi hisob-faktura oynasida kompaniyaning JORIY tarifi (oxirgi hisob-fakturadagi emas)", async () => {
    render(<CompanyBilling company={company} canManage currentTariff="Premium" tariffName={tariffName} />);
    await userEvent.click(screen.getByRole("button", { name: "Hisob-faktura yaratish" }));
    const dialog = screen.getByTestId("invoice-create-dialog");
    expect(dialog).toHaveTextContent("Premium");
    expect(dialog).not.toHaveTextContent("Biznes");
  });

  it("davr maʼlum boʻlmasa «Keyingi hisob-faktura» oxirida ortiqcha « · » yoʻq", () => {
    state.auto = { enabled: true, state: "WAITING", issueOn: "2026-12-08" };
    render(<CompanyBilling company={company} canManage currentTariff="Biznes" tariffName={tariffName} />);
    expect(screen.getByTestId("kpi-next").textContent).toContain("08.12.2026 kuni chiqariladi");
    expect(screen.getByTestId("kpi-next").textContent).not.toMatch(/chiqariladi\s*·/);
  });

  it("faqat koʻrish (Sotuv): tugmalar yoʻq, ogohlantirish bor", () => {
    render(<CompanyBilling company={company} canManage={false} currentTariff="Biznes" tariffName={tariffName} />);
    expect(screen.queryByRole("button", { name: "Toʻlovni qoʻlda kiritish" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Hisob-faktura yaratish" })).not.toBeInTheDocument();
    expect(screen.getByText(/Siz bu boʻlimni faqat koʻrasiz/)).toBeInTheDocument();
  });

  it("yuklanish, xato va ruxsat yoʻq holatlari", () => {
    state.summary = undefined;
    const { unmount } = render(<CompanyBilling company={company} canManage currentTariff="Biznes" tariffName={tariffName} />);
    expect(screen.getByTestId("company-billing-loading")).toBeInTheDocument();
    unmount();
    state.error = new ApiError(500, { status: 500, detail: "Server xatosi" });
    const second = render(<CompanyBilling company={company} canManage currentTariff="Biznes" tariffName={tariffName} />);
    expect(screen.getByText("Maʼlumot yuklanmadi")).toBeInTheDocument();
    second.unmount();
    state.error = new ApiError(403, { status: 403, detail: "Ruxsat yoʻq" });
    render(<CompanyBilling company={company} canManage currentTariff="Biznes" tariffName={tariffName} />);
    expect(screen.getByText(/Egasi, Sotuv va Buxgalter rollariga ochiq/)).toBeInTheDocument();
  });
});
