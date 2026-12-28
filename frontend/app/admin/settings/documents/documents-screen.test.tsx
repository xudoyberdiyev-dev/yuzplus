import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, screen, within } from "@testing-library/react";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { LegalOverview, NotAccepted } from "@/features/platform/legal";
import { DocumentsScreen } from "./documents-screen";

const removeDraft = vi.fn();
const saveDraft = vi.fn();
const publishDraft = vi.fn();
let overview: LegalOverview;
let notAccepted: NotAccepted[] = [];

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
  usePathname: () => "/admin/settings/documents",
}));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "egasi", permissions: ["settings.manage"] } }),
  };
});
vi.mock("@/features/platform/legal", async (orig) => {
  const real = await orig<typeof import("@/features/platform/legal")>();
  const idle = { isPending: false, mutate: vi.fn() };
  return {
    ...real,
    useLegal: () => ({ isError: false, data: overview, refetch: vi.fn() }),
    useLegalNotAccepted: () => ({ isError: false, data: notAccepted, refetch: vi.fn() }),
    useLegalDraft: (id: number | null) => ({
      isError: false,
      refetch: vi.fn(),
      data:
        id == null
          ? undefined
          : {
              id,
              kind: "OFFER",
              version: "2.2",
              effectiveOn: "2027-02-01",
              summaryLatn: "Narxlar boʻlimi",
              bodyLatn: "Matn",
              rowVersion: 3,
              updatedAt: "2026-12-26T10:00:00Z",
            },
    }),
    usePublishLegal: () => idle,
    useSaveLegalDraft: () => ({ isPending: false, mutate: saveDraft }),
    usePublishLegalDraft: () => ({ isPending: false, mutate: publishDraft }),
    useDeleteLegalDraft: () => ({ isPending: false, mutate: removeDraft }),
  };
});

function renderScreen() {
  return render(
    <QueryClientProvider client={new QueryClient()}>
      <DocumentsScreen />
    </QueryClientProvider>,
  );
}

const version = {
  id: 11,
  kind: "OFFER" as const,
  version: "2.1",
  status: "CURRENT" as const,
  effectiveOn: "2026-09-01",
  publishedAt: "2026-07-31T05:00:00Z",
  author: "Dilshod Karimov",
  summaryLatn: "Qoʻshimcha modullar",
  accepted: 1,
};

describe("SA6-6b: hujjat versiyalari — qoralama, PDF, qabul qilmaganlar", () => {
  beforeEach(() => {
    removeDraft.mockReset();
    saveDraft.mockReset();
    publishDraft.mockReset();
    notAccepted = [];
    overview = {
      companies: 2,
      earliestEffective: "2027-01-26",
      kinds: [
        {
          kind: "OFFER",
          current: "2.1",
          acceptedCurrent: 1,
          versions: [version],
          draft: { id: 5, version: "2.2", summaryLatn: "Narxlar boʻlimi", updatedAt: "2026-12-26T10:00:00Z", author: "Dilshod Karimov" },
        },
        { kind: "PRIVACY", acceptedCurrent: 0, versions: [] },
        { kind: "PERSONAL_DATA", acceptedCurrent: 0, versions: [] },
      ],
    };
  });

  it("qoralama «Qoralama» holati bilan, qabul qilganlar va eʼlon sanasi yoʻq", () => {
    renderScreen();
    const row = screen.getByTestId("legal-draft-row");
    expect(within(row).getByText("Qoralama")).toBeInTheDocument();
    expect(within(row).getByText("2.2")).toBeInTheDocument();
    expect(within(row).getAllByText("—").length).toBeGreaterThanOrEqual(2);
    expect(within(row).getByRole("button", { name: "Qoralamani tahrirlash" })).toBeInTheDocument();
  });

  it("«Qabul qilganlar» — son va progress chizigʻi; arxiv va qoralamada yoʻq", () => {
    overview.kinds[0].versions = [version, { ...version, id: 10, version: "2.0", status: "ARCHIVED", accepted: 2 }];
    renderScreen();
    const bars = screen.getAllByRole("progressbar", { name: "Qabul qilganlar" });
    expect(bars).toHaveLength(1);
    expect(bars[0]).toHaveAttribute("aria-valuenow", "50");
    expect(bars[0]).toHaveAttribute("aria-valuemax", "100");
    expect(bars[0]).toHaveAttribute("aria-valuetext", "1 / 2 · 50%");
    expect(bars[0].firstElementChild).toHaveStyle({ width: "50%" });
  });

  it("kompaniya yoʻq (0) — progress chizigʻi yaroqli: 0 / 100, son minglar ajratgichi bilan", () => {
    overview.companies = 0;
    overview.kinds[0].versions = [{ ...version, accepted: 0 }];
    renderScreen();
    const bar = screen.getByRole("progressbar", { name: "Qabul qilganlar" });
    expect(bar).toHaveAttribute("aria-valuemin", "0");
    expect(bar).toHaveAttribute("aria-valuemax", "100");
    expect(bar).toHaveAttribute("aria-valuenow", "0");
  });

  it("katta son — minglar ajratgichi (formatQuantity)", () => {
    overview.companies = 1240;
    overview.kinds[0].versions = [{ ...version, accepted: 1200 }];
    renderScreen();
    expect(screen.getByText("1 200 / 1 240")).toBeInTheDocument();
  });

  it("qoida izohi — oddiy ikkilamchi matn (dizayn), ogohlantirish qutisi emas", () => {
    renderScreen();
    const note = screen.getByTestId("settings-note");
    expect(note).toHaveTextContent(/Kuchga kirgandan keyin/);
    expect(note.closest("[role=alert], [role=status]")).toBeNull();
  });

  it("qoralama yoʻq va versiya yoʻq — boʻsh holat", () => {
    overview.kinds[0] = { kind: "OFFER", acceptedCurrent: 0, versions: [] };
    renderScreen();
    expect(screen.getByText("Hali versiya eʼlon qilinmagan")).toBeInTheDocument();
    expect(screen.queryByTestId("legal-draft-row")).toBeNull();
  });

  it("qoralamani oʻchirish — tasdiqdan keyin", () => {
    renderScreen();
    fireEvent.click(screen.getByRole("button", { name: "Qoralamani oʻchirish" }));
    expect(screen.getByText("Ommaviy oferta 2.2 qoralamasini oʻchirasizmi?")).toBeInTheDocument();
    const dialog = screen.getByText("Ommaviy oferta 2.2 qoralamasini oʻchirasizmi?").closest("dialog") as HTMLElement;
    fireEvent.click(within(dialog).getByRole("button", { name: "Qoralamani oʻchirish", hidden: true }));
    expect(removeDraft).toHaveBeenCalledWith(5, expect.anything());
  });

  it("qoralamani tahrirlash — matn yuklanadi, saqlash rowVersion bilan", () => {
    renderScreen();
    fireEvent.click(screen.getByRole("button", { name: "Qoralamani tahrirlash" }));
    expect(screen.getByText("Ommaviy oferta · 2.2 qoralamasidan")).toBeInTheDocument();
    expect(screen.getByDisplayValue("Matn")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Qoralamani saqlash" }));
    expect(saveDraft).toHaveBeenCalledWith(
      { id: 5, body: expect.objectContaining({ version: "2.2", bodyLatn: "Matn", rowVersion: 3, kind: undefined }) },
      expect.anything(),
    );
  });

  it("PDF — eʼlon qilingan versiya yangi oynada ochiladi (oyna bosishda, fayl — umumiy yordamchi orqali)", () => {
    const open = vi.spyOn(window, "open").mockReturnValue(null);
    const fetched = vi.spyOn(globalThis, "fetch").mockReturnValue(new Promise(() => undefined));
    renderScreen();
    fireEvent.click(screen.getByRole("button", { name: "2.1-versiyani PDF sifatida yuklab olish" }));
    expect(open).toHaveBeenCalledWith("", "_blank");
    expect(fetched.mock.calls[0]?.[0]).toBe("/api/platform/legal/11/pdf");
    open.mockRestore();
    fetched.mockRestore();
  });

  it("«Qabul qilmaganlar» — administrator ismi va oxirgi kirish (Toshkent vaqti)", () => {
    notAccepted = [
      { companyId: 3, name: "Shifo Farm", status: "ACTIVE", adminName: "Rustam Aliyev", adminLastLoginAt: "2026-10-04T09:05:00Z" },
      { companyId: 4, name: "Nur Med", status: "TRIAL" },
    ];
    renderScreen();
    fireEvent.click(screen.getByRole("button", { name: "Qabul qilmaganlar" }));
    expect(screen.getByText("Rustam Aliyev · administrator")).toBeInTheDocument();
    expect(screen.getByText("04.10.2026, 14:05")).toBeInTheDocument();
    expect(screen.getByText("Administrator topilmadi")).toBeInTheDocument();
    expect(screen.getByText("Hali kirmagan")).toBeInTheDocument();
  });
});
