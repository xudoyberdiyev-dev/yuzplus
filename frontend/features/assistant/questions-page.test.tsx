import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { filterQuestions, parsePeriod, parseView, type QuestionStat, viewCounts } from "./questions-model";
import { AssistantQuestionsPage } from "./questions-page";

const state: {
  features: string[];
  permissions: string[];
  query: { data?: QuestionStat[]; isLoading: boolean; isError: boolean; error?: unknown };
  params: string;
  replaced: string[];
} = { features: [], permissions: [], query: { isLoading: false, isError: false }, params: "", replaced: [] };

vi.mock("next/navigation", () => ({
  usePathname: () => "/settings/assistant",
  useSearchParams: () => new URLSearchParams(state.params),
  useRouter: () => ({ replace: (u: string) => state.replaced.push(u) }),
}));
vi.mock("@/features/auth/session", () => ({
  useMe: () => ({ data: { permissions: state.permissions, features: state.features } }),
}));
vi.mock("@/features/auth/use-feature", () => ({ useFeature: (k: string) => state.features.includes(k) }));
vi.mock("@tanstack/react-query", () => ({ useQuery: () => ({ ...state.query, refetch: vi.fn() }) }));

const ROWS: QuestionStat[] = [
  { question: "Kassani qanday yopaman", count: 5, unanswered: 3, notHelpful: 0, lastAsked: "2026-12-26T09:15:00Z" },
  { question: "STIR [STIR] mijoz qoʻshish", count: 2, unanswered: 0, notHelpful: 2, lastAsked: "2026-12-25T10:00:00Z" },
  { question: "Yangi buyurtma", count: 9, unanswered: 0, notHelpful: 0, lastAsked: "2026-12-27T08:00:00Z" },
];

beforeEach(() => {
  state.features = ["new_features", "ai_assistant"];
  state.permissions = ["settings.view", "settings.edit"];
  state.query = { data: ROWS, isLoading: false, isError: false };
  state.params = "";
  state.replaced = [];
});

describe("YAI «Xodimlar savollari» modeli", () => {
  it("filtr: javobsiz, «Yordam bermadi», qidiruv (tutuq belgisiz)", () => {
    expect(filterQuestions(ROWS, "UNANSWERED", "").map((r) => r.count)).toEqual([5]);
    expect(filterQuestions(ROWS, "NOT_HELPFUL", "").map((r) => r.count)).toEqual([2]);
    expect(filterQuestions(ROWS, "ALL", "qoshish").map((r) => r.count)).toEqual([2]);
    expect(filterQuestions(ROWS, "ALL", "  KASSA ").map((r) => r.count)).toEqual([5]);
    expect(viewCounts(ROWS)).toEqual({ ALL: 3, UNANSWERED: 1, NOT_HELPFUL: 1 });
    expect(parsePeriod("90")).toBe("90");
    expect(parsePeriod("1000")).toBe("30");
    expect(parseView("NOT_HELPFUL")).toBe("NOT_HELPFUL");
    expect(parseView("x")).toBe("ALL");
  });
});

describe("YAI «Xodimlar savollari» sahifasi", () => {
  it("roʻyxat: savol (yashirilgan), soni, javobsiz va «Yordam bermadi», shaxsiy maʼlumot eslatmasi", () => {
    render(<AssistantQuestionsPage />);
    expect(screen.getByRole("heading", { name: "Xodimlar savollari" })).toBeTruthy();
    expect(screen.getByText(/Shaxsiy maʼlumot yashirilgan/)).toBeTruthy();
    expect(screen.getByText("Kassani qanday yopaman")).toBeTruthy();
    expect(screen.getByText("STIR [STIR] mijoz qoʻshish")).toBeTruthy();
    expect(screen.getByText("Javobsiz: 3")).toBeTruthy();
    expect(screen.getByText("Yordam bermadi: 2")).toBeTruthy();
  });

  it("«Yordam bermadi» koʻrinishi URL’dan; davr va koʻrinish URL’ga yoziladi", async () => {
    state.params = "view=NOT_HELPFUL";
    render(<AssistantQuestionsPage />);
    expect(screen.queryByText("Kassani qanday yopaman")).toBeNull();
    expect(screen.getByText("STIR [STIR] mijoz qoʻshish")).toBeTruthy();
    await userEvent.click(screen.getByRole("tab", { name: /7 kun/ }));
    expect(state.replaced.at(-1)).toBe("/settings/assistant?view=NOT_HELPFUL&days=7");
  });

  it("qidiruv mos savol topmasa — boʻsh holat", async () => {
    render(<AssistantQuestionsPage />);
    await userEvent.type(screen.getByRole("searchbox"), "qwerty");
    expect(screen.getByText("Mos savol topilmadi")).toBeTruthy();
  });

  it("savol yoʻq — boʻsh holat", () => {
    state.query = { data: [], isLoading: false, isError: false };
    render(<AssistantQuestionsPage />);
    expect(screen.getByText("Hali savol yoʻq")).toBeTruthy();
  });

  it("xato — qayta urinish", () => {
    state.query = { isLoading: false, isError: true, error: new Error("x") };
    render(<AssistantQuestionsPage />);
    expect(screen.queryByText("Kassani qanday yopaman")).toBeNull();
    expect(screen.getByRole("button", { name: /Qayta/ })).toBeTruthy();
  });

  it("ruxsat yoʻq yoki «AI yordamchi» oʻchiq — ruxsat yoʻq holati", () => {
    state.permissions = ["settings.view"];
    const { unmount } = render(<AssistantQuestionsPage />);
    expect(screen.getByText(/faqat Direktor va kompaniya egasi/)).toBeTruthy();
    unmount();
    state.permissions = ["settings.edit"];
    state.features = ["new_features"];
    render(<AssistantQuestionsPage />);
    expect(screen.getByText(/faqat Direktor va kompaniya egasi/)).toBeTruthy();
    expect(screen.queryByText("Kassani qanday yopaman")).toBeNull();
  });
});
