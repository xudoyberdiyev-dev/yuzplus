import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { CompanyRow, TariffRow } from "./api";
import { StatusDialog, TariffDialog, TrialDialog } from "./company-dialogs";

const calls: { status: unknown[]; tariff: unknown[]; trial: unknown[] } = { status: [], tariff: [], trial: [] };

vi.mock("./api", async (orig) => {
  const real = await orig<typeof import("./api")>();
  const hook = (k: keyof typeof calls) => () => ({ mutate: (body: unknown) => calls[k].push(body), isPending: false });
  return { ...real, useCompanyStatus: hook("status"), useCompanyTariff: hook("tariff"), useCompanyTrial: hook("trial") };
});

const plan = (code: string, name: string, b: number, u: number, w: number): TariffRow => ({
  id: b,
  code,
  name,
  companies: 0,
  activeCompanies: 0,
  trialCompanies: 0,
  maxBranches: b,
  maxUsers: u,
  maxWarehouses: w,
  modules: [],
  price: "1200000.00",
  status: "ACTIVE",
});
const tariffs = [plan("START", "Start", 1, 10, 1), plan("BUSINESS", "Biznes", 3, 25, 3), plan("CORPORATE", "Korporativ", 10, 100, 10)];

const company: CompanyRow = {
  id: 7,
  name: "Barakali Savdo",
  industry: "FMCG",
  status: "ACTIVE",
  tariff: "BUSINESS",
  createdAt: "2026-11-13T05:00:00Z",
  employees: 27,
  branches: 3,
  warehouses: 2,
};

beforeEach(() => {
  calls.status = [];
  calls.tariff = [];
  calls.trial = [];
});

describe("SA2-4 kompaniya kartasi oynalari", () => {
  it("sonlar minglar ajratgichi bilan (U+00A0): 1240 → «1 240»", () => {
    render(<StatusDialog company={{ ...company, employees: 1240, branches: 1001, warehouses: 12000 }} onClose={() => {}} />);
    // Standart normalizator U+00A0 ni oddiy boʻsh joyga aylantiradi — xom matnni tekshiramiz.
    const raw = document.body.textContent ?? "";
    expect(raw).toContain("1\u00A0240 ta xodim");
    expect(raw).toContain("1\u00A0001 filial va 12\u00A0000 ombor");
  });

  it("toʻxtatish: sabab va nom yozilmaguncha yuborilmaydi", async () => {
    const user = userEvent.setup();
    render(<StatusDialog company={company} onClose={() => {}} />);
    const btn = screen.getByRole("button", { name: "Kompaniyani toʻxtatish" });
    expect(btn).toBeDisabled();
    await user.type(screen.getByLabelText(/Tasdiqlash uchun/), "Barakali Savdo");
    await user.click(btn);
    expect(screen.getByText("Sababni yozing — u auditga tushadi.")).toBeInTheDocument();
    expect(calls.status).toEqual([]);
    await user.type(screen.getByLabelText(/Sabab/), "Toʻlov qilinmagan");
    await user.click(btn);
    expect(calls.status).toEqual([{ id: 7, status: "SUSPENDED", reason: "Toʻlov qilinmagan" }]);
  });

  it("qayta faollashtirish — nom soʻralmaydi", async () => {
    const user = userEvent.setup();
    render(<StatusDialog company={{ ...company, status: "SUSPENDED" }} onClose={() => {}} />);
    expect(screen.queryByLabelText(/Tasdiqlash uchun/)).toBeNull();
    await user.type(screen.getByLabelText(/Sabab/), "Toʻladi");
    await user.click(screen.getByRole("button", { name: "Kompaniyani qayta faollashtirish" }));
    expect(calls.status).toEqual([{ id: 7, status: "ACTIVE", reason: "Toʻladi" }]);
  });

  it("tarif: pastroq tarifga sigʻmasa tugma oʻchiq, yuqorisiga — sabab bilan", async () => {
    const user = userEvent.setup();
    render(<TariffDialog company={company} tariffs={tariffs} onClose={() => {}} />);
    const btn = screen.getByRole("button", { name: "Tarifni oʻzgartirish" });
    expect(btn).toBeDisabled();
    await user.click(screen.getByRole("radio", { name: /^Start/ }));
    expect(screen.getByText(/Start tarifiga oʻtib boʻlmaydi/)).toBeInTheDocument();
    expect(btn).toBeDisabled();
    await user.click(screen.getByRole("radio", { name: /^Korporativ/ }));
    expect(btn).toBeEnabled();
    await user.type(screen.getByLabelText(/Sabab/), "Mijoz soʻradi");
    await user.click(btn);
    expect(calls.tariff).toEqual([{ id: 7, tariff: "CORPORATE", reason: "Mijoz soʻradi" }]);
  });

  it("sinov: +7 kun va boshqa sana 30 kundan oshsa — xato", async () => {
    const user = userEvent.setup();
    const trial = { ...company, status: "TRIAL", trialEndsAt: "2026-11-27T05:00:00Z" };
    render(<TrialDialog company={trial} onClose={() => {}} />);
    expect(screen.getByTestId("trial-new-end")).toHaveTextContent("04.12.2026");
    expect(screen.getByTestId("trial-new-end")).toHaveTextContent("21");
    await user.click(screen.getByRole("radio", { name: "Boshqa sana" }));
    await user.type(screen.getByLabelText("Yangi tugash sanasi"), "15122026");
    expect(screen.getByText(/Eng kech sana: 13\.12\.2026\./)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Muddatni uzaytirish" })).toBeDisabled();
    await user.clear(screen.getByLabelText("Yangi tugash sanasi"));
    await user.type(screen.getByLabelText("Yangi tugash sanasi"), "10122026");
    await user.type(screen.getByLabelText(/Sabab/), "Koʻchirish tugamagan");
    await user.click(screen.getByRole("button", { name: "Muddatni uzaytirish" }));
    expect(calls.trial).toEqual([{ id: 7, days: 13, reason: "Koʻchirish tugamagan" }]);
  });
});
