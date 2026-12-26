import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, screen } from "@testing-library/react";
import type { ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { AnnouncementList, AnnouncementRow } from "@/features/platform/announcements";
import { AnnouncementsScreen } from "./announcements-screen";

let list: AnnouncementList = { recipients: 49, active: 42, trial: 7, announcements: [] };

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
  usePathname: () => "/admin/settings/announcements",
}));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "egasi", permissions: ["settings.manage"] } }),
  };
});
vi.mock("@/features/platform/announcements", async (orig) => {
  const real = await orig<typeof import("@/features/platform/announcements")>();
  return { ...real, useAnnouncements: () => ({ isError: false, data: list, refetch: vi.fn() }) };
});

const row = (over: Partial<AnnouncementRow>): AnnouncementRow => ({
  id: 1,
  titleLatn: "Yangi: mahsulotlarni Excelʼdan import qilish",
  bodyLatn: "Matn",
  tone: "INFO",
  dismissible: true,
  audience: "ALL",
  companies: [],
  recipients: 49,
  startsAt: "2026-11-02T04:00:00Z",
  endsAt: "2026-11-09T13:00:00Z",
  publishedAt: "2026-11-02T04:00:00Z",
  status: "ENDED",
  createdAt: "2026-11-01T10:00:00Z",
  author: "Dilshod Karimov",
  ...over,
});

function renderScreen() {
  return render(
    <QueryClientProvider client={new QueryClient()}>
      <AnnouncementsScreen />
    </QueryClientProvider>,
  );
}

describe("SA6-4 eʼlonlar roʻyxati", () => {
  it("boʻsh — «Hali eʼlon yoʻq», qabul qiluvchilar soni sarlavha ostida", () => {
    renderScreen();
    expect(screen.getByRole("heading", { name: "Hali eʼlon yoʻq" })).toBeInTheDocument();
    expect(screen.getByText("49")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Eʼlon yaratish" })).toBeInTheDocument();
  });

  it("jadval: holat, kimga, davr; HTML sarlavha — oddiy matn; qoralamada «Eʼlon qilish»", () => {
    list = {
      ...list,
      announcements: [
        row({ id: 2, titleLatn: "<img src=x onerror=alert(1)>", status: "DRAFT", startsAt: undefined, publishedAt: undefined }),
        row({ id: 3, audience: "SELECTED", recipients: 3, companies: [{ id: 5, name: "Malham Farm" }], status: "ACTIVE" }),
      ],
    };
    const { container } = renderScreen();
    expect(screen.getByText("<img src=x onerror=alert(1)>")).toBeInTheDocument();
    expect(container.querySelector("img")).toBeNull();
    expect(screen.getByText("Qoralama")).toBeInTheDocument();
    expect(screen.getByText("Faol")).toBeInTheDocument();
    expect(screen.getByText("02.11 09:00 – 09.11 18:00")).toBeInTheDocument();
    expect(screen.getByText(/Tanlangan/)).toBeInTheDocument();
    fireEvent.click(screen.getAllByRole("button", { name: "Harakatlar" })[0]);
    expect(screen.getByRole("menuitem", { name: /Eʼlon qilish/ })).toBeInTheDocument();
    list = { ...list, announcements: [] };
  });
});
