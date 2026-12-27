import { act, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { SupportTicketRow } from "@/features/platform/support-api";
import { SupportScreen } from "./support-screen";

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));

const row: SupportTicketRow = {
  id: 1051,
  channel: "TELEGRAM",
  companyId: 7,
  companyName: "Shifo-Nur Farm",
  createdAt: "2026-11-25T08:20:00Z",
  firstResponseDueAt: "2026-11-25T09:20:00Z",
  lastMessageAt: "2026-11-25T10:58:00Z",
  priority: "MEDIUM",
  requesterName: "Rustam Xolmatov",
  sla: "OK",
  slaMinutes: 60,
  status: "IN_PROGRESS",
  subject: "Ombordagi qoldiq notoʻgʻri",
} as SupportTicketRow;

const filters: unknown[] = [];
const idle = { isPending: false, mutate: vi.fn() };

vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "madina", permissions: ["support.work"] } }),
    useCompanies: () => ({ isSuccess: true, data: { companies: [], secondLayer: true } }),
  };
});

vi.mock("@/features/platform/support-api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/support-api")>();
  return {
    ...real,
    useSupportTickets: (f: unknown) => {
      filters.push(f);
      return { isPending: false, isError: false, data: { tickets: [row], counts: { mine: 0, unassigned: 1, all: 1 } } };
    },
    useSupportTicket: () => ({
      isPending: false,
      isError: false,
      data: { ticket: row, messages: [], version: 1, companyStatus: "TRIAL" },
    }),
    useSupportStaff: () => ({ isPending: false, data: [] }),
    useSupportReply: () => idle,
    useSupportStatus: () => ({ ...idle, variables: undefined }),
    useSupportAssign: () => idle,
    useSupportCreate: () => idle,
  };
});

describe("SA-KARKAS 3: murojaat oʻng paneli", () => {
  it("«Kompaniya» bloki — nomi kartaga havola, holat belgisi va «Kompaniya kartasini ochish»", async () => {
    render(<SupportScreen />);
    await userEvent.click(screen.getByRole("button", { name: /Ombordagi qoldiq/ }));
    const block = screen.getByTestId("sup-company");
    const links = block.querySelectorAll("a");
    expect(links).toHaveLength(2);
    links.forEach((a) => expect(a).toHaveAttribute("href", "/admin/companies/7"));
    expect(block).toHaveTextContent("Shifo-Nur Farm");
    expect(block).toHaveTextContent("Sinov");
    expect(block).toHaveTextContent("Kompaniya kartasini ochish");
  });

  it("sarlavha chap ustunda, segmentlar — tablar, roʻyxatda qisqa sana", () => {
    render(<SupportScreen />);
    expect(screen.getByRole("heading", { level: 1, name: "Murojaatlar" })).toBeInTheDocument();
    expect(screen.getAllByRole("tab").map((x) => x.textContent)).toEqual(["Menga biriktirilgan0", "Masʼulsiz1", "Barchasi1"]);
    expect(screen.getByRole("tab", { name: /Barchasi/ })).toHaveAttribute("aria-selected", "true");
    // 25.11.2026 — bugun emas: «25.11»
    expect(screen.getByTitle("25.11.2026, 15:58")).toHaveTextContent(/^25\.11$/);
  });

  it("segmentlar: ←/→ va Home/End, fokus faqat tanlangan tabda", async () => {
    render(<SupportScreen />);
    const tabs = screen.getAllByRole("tab");
    expect(tabs.map((x) => x.tabIndex)).toEqual([-1, -1, 0]);
    tabs[2].focus();
    await userEvent.keyboard("{ArrowRight}");
    expect(screen.getAllByRole("tab")[0]).toHaveAttribute("aria-selected", "true");
    expect(screen.getAllByRole("tab")[0]).toHaveFocus();
    await userEvent.keyboard("{ArrowLeft}");
    expect(screen.getAllByRole("tab")[2]).toHaveFocus();
    await userEvent.keyboard("{Home}");
    expect(screen.getAllByRole("tab")[0]).toHaveAttribute("aria-selected", "true");
    await userEvent.keyboard("{End}");
    expect(screen.getAllByRole("tab")[2]).toHaveAttribute("aria-selected", "true");
  });
});

describe("SA-KARKAS 3: murojaat filtr chiplari", () => {
  it("Holat, Ustuvorlik, Kanal — serverga yuboriladi; hammasini tozalash", async () => {
    render(<SupportScreen />);
    for (const [chip, option] of [
      ["Holat", "Jarayonda"],
      ["Ustuvorlik", "Yuqori"],
      ["Kanal", "Telefon"],
    ]) {
      await userEvent.click(screen.getByRole("button", { name: chip }));
      await userEvent.click(screen.getByRole("radio", { name: option }));
    }
    expect(filters.at(-1)).toMatchObject({ status: "IN_PROGRESS", priority: "HIGH", channel: "PHONE" });
    await userEvent.click(screen.getByRole("button", { name: "Filtrlarni tozalash" }));
    expect(filters.at(-1)).toMatchObject({ status: undefined, priority: undefined, channel: undefined });
  });
});

describe("roʻyxatdagi qisqa vaqt yarim tunda yangilanadi", () => {
  afterEach(() => vi.useRealTimers());
  it("23:59 da «15:58», yarim tundan keyin — «25.11»", () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"] });
    vi.setSystemTime(new Date("2026-11-25T18:59:30Z")); // Toshkent: 25.11.2026 23:59:30
    render(<SupportScreen />);
    const stamp = screen.getByTitle("25.11.2026, 15:58");
    expect(stamp).toHaveTextContent(/^15:58$/);
    act(() => {
      vi.advanceTimersByTime(60_000);
    });
    expect(stamp).toHaveTextContent(/^25\.11$/);
  });
});
