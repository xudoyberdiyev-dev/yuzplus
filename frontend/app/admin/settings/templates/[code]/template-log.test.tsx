import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { MessageLogFilter, MessageLogRow } from "@/features/platform/messages";
import { ApiError } from "@/lib/api/client";
import { TemplateLog } from "./template-log";

type LogState = { isError: boolean; error?: unknown; data?: MessageLogRow[] };
const state: { log: LogState; filters: MessageLogFilter[] } = { log: { isError: false, data: [] }, filters: [] };

vi.mock("@/features/platform/messages", async (orig) => {
  const real = await orig<typeof import("@/features/platform/messages")>();
  return {
    ...real,
    useMessageLog: (_code: string, filter: MessageLogFilter) => {
      state.filters.push(filter);
      return { ...state.log, refetch: vi.fn() };
    },
  };
});

const ROWS: MessageLogRow[] = [
  {
    id: 3,
    templateCode: "INVOICE_ISSUED",
    channel: "TELEGRAM",
    companyId: 7,
    companyName: "Shifo-Nur Farm",
    recipientKind: "EMPLOYEE",
    status: "SENT",
    test: false,
    createdAt: "2026-12-24T09:00:00Z",
  },
  {
    id: 2,
    templateCode: "INVOICE_ISSUED",
    channel: "EMAIL",
    companyId: 7,
    companyName: "Shifo-Nur Farm",
    recipientKind: "COMPANY",
    status: "SKIPPED",
    reason: "NOT_CONFIGURED",
    test: false,
    createdAt: "2026-12-24T09:00:00Z",
  },
  {
    id: 1,
    templateCode: "INVOICE_ISSUED",
    channel: "TELEGRAM",
    recipientKind: "ACCOUNT",
    recipientLogin: "egasi",
    status: "FAILED",
    reason: "SEND_ERROR",
    test: true,
    createdAt: "2026-12-24T08:00:00Z",
    createdBy: "egasi",
  },
];

describe("SA4-2 yuborishlar jurnali", () => {
  beforeEach(() => {
    state.log = { isError: false, data: [] };
    state.filters = [];
  });

  it("qatorlar: qabul qiluvchi turi, holat ikonka+soʻz, sabab, sinov belgisi", () => {
    state.log = { isError: false, data: ROWS };
    render(<TemplateLog code="INVOICE_ISSUED" channels={["EMAIL", "SMS", "TELEGRAM"]} autoSend />);
    const rows = screen.getAllByRole("row");
    expect(rows).toHaveLength(4);
    expect(within(rows[1]!).getByText("Shifo-Nur Farm · direktor")).toBeInTheDocument();
    expect(within(rows[1]!).getByText("Yuborildi")).toBeInTheDocument();
    expect(within(rows[2]!).getByText("Xizmat sozlanmagan")).toBeInTheDocument();
    expect(within(rows[2]!).getByText("Yuborilmadi")).toBeInTheDocument();
    expect(within(rows[3]!).getByText("Platforma xodimi · egasi")).toBeInTheDocument();
    expect(within(rows[3]!).getByText("Sinov")).toBeInTheDocument();
    expect(within(rows[3]!).getByText("Bot javob bermadi")).toBeInTheDocument();
    expect(screen.queryByText(/Avtomatik yuborish oʻchiq/)).not.toBeInTheDocument();
  });

  it("boʻsh, yuklanish, xato va ruxsat yoʻq holatlari", () => {
    const { unmount } = render(<TemplateLog code="INVOICE_ISSUED" channels={["TELEGRAM"]} autoSend={false} />);
    expect(screen.getByText("Hali yuborish yoʻq")).toBeInTheDocument();
    expect(screen.getByText(/Avtomatik yuborish oʻchiq/)).toBeInTheDocument();
    unmount();

    state.log = { isError: false, data: undefined };
    const loading = render(<TemplateLog code="INVOICE_ISSUED" channels={["TELEGRAM"]} autoSend />);
    expect(screen.getByTestId("log-loading")).toBeInTheDocument();
    loading.unmount();

    state.log = { isError: true, error: new ApiError(403, undefined) };
    const forbidden = render(<TemplateLog code="INVOICE_ISSUED" channels={["TELEGRAM"]} autoSend />);
    expect(screen.getByText("Ruxsat yoʻq")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Qayta urinish" })).not.toBeInTheDocument();
    forbidden.unmount();

    state.log = { isError: true, error: new ApiError(500, undefined) };
    render(<TemplateLog code="INVOICE_ISSUED" channels={["TELEGRAM"]} autoSend />);
    expect(screen.getByText("Maʼlumot yuklanmadi")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Qayta urinish" })).toBeInTheDocument();
  });

  it("holat filtri soʻrovga uzatiladi", async () => {
    const user = userEvent.setup();
    render(<TemplateLog code="INVOICE_ISSUED" channels={["TELEGRAM"]} autoSend />);
    await user.click(screen.getByRole("combobox", { name: "Holat" }));
    await user.click(screen.getByRole("option", { name: "Xato" }));
    expect(state.filters.at(-1)).toEqual({ status: "FAILED", channel: null });
    expect(screen.getByText("Filtrga mos yuborish yoʻq")).toBeInTheDocument();
  });
});
