import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api/errors";
import { renderIntl as render } from "@/test/render";
import { suggestionGroup } from "./api";
import { shouldDock } from "./dock";
import { HelpPanel, HelpWidget } from "./help-widget";

type AskOpts = { onSuccess?: (r: unknown) => void; onError?: (e: unknown) => void };

const state: {
  features: string[];
  pending: boolean;
  asked: { question: string; page: string }[];
  reply: (o: AskOpts) => void;
  helpful: unknown[];
} = { features: [], pending: false, asked: [], reply: () => {}, helpful: [] };

vi.mock("next/navigation", () => ({ usePathname: () => "/orders" }));
vi.mock("@/features/auth/session", () => ({ useMe: () => ({ data: { fullName: "Dilshod Aliyev", features: state.features } }) }));
vi.mock("@/features/auth/use-feature", () => ({ useFeature: (k: string) => state.features.includes(k) }));
vi.mock("@/features/feedback/screenshot", async (orig) => ({
  ...(await orig<typeof import("@/features/feedback/screenshot")>()),
  captureScreen: vi.fn(async () => new Blob(["x"], { type: "image/jpeg" })),
}));
vi.mock("./api", async (orig) => {
  const real = await orig<typeof import("./api")>();
  return {
    ...real,
    useAsk: () => ({
      isPending: state.pending,
      mutate: (v: { question: string; page: string }, o: AskOpts) => {
        state.asked.push(v);
        state.reply(o);
      },
    }),
    useHelpful: () => ({
      isPending: false,
      mutate: (v: unknown, o: { onSuccess?: () => void }) => {
        state.helpful.push(v);
        o.onSuccess?.();
      },
    }),
  };
});

beforeEach(() => {
  state.features = ["new_features", "ai_assistant"];
  state.pending = false;
  state.asked = [];
  state.helpful = [];
  state.reply = (o) =>
    o.onSuccess?.({
      id: 7,
      answered: true,
      answer: "1. «Yangi buyurtma» ni bosing.\n2. Mijozni tanlang.",
      source: "ai",
      remainingToday: 19,
    });
});

describe("YAI Yordam oynasi", () => {
  it("«Yangi imkoniyatlar» oʻchiq — tugma yoʻq", () => {
    state.features = [];
    render(<HelpWidget />);
    expect(screen.queryByRole("button", { name: "Yordam" })).toBeNull();
  });

  it("tugma oynani ochadi: salom, tavsiyalar, eslatma; «Muammo yuborish» hali yoʻq", async () => {
    render(<HelpWidget />);
    await userEvent.click(screen.getByRole("button", { name: "Yordam" }));
    expect(screen.getByText("Salom, Dilshod! Dastur boʻyicha nima tushunarsiz?")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Yangi buyurtma qanday yaratiladi?" })).toBeInTheDocument();
    expect(screen.getByText("Mijoz nomi yoki summa yozmang")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Muammo yuborish" })).toBeNull();
  });

  it("javobdan keyin «Yordam berdi» va «Muammo yuborish»; sahifa yoʻli soʻrov parametrlarisiz", async () => {
    render(<HelpPanel onClose={() => {}} />);
    await userEvent.type(screen.getByRole("textbox", { name: "Savolingizni yozing…" }), "Yangi buyurtma qanday?");
    await userEvent.click(screen.getByRole("button", { name: "Savolni yuborish" }));
    expect(state.asked).toEqual([{ question: "Yangi buyurtma qanday?", page: "/orders" }]);
    expect(screen.getByText(/«Yangi buyurtma» ni bosing\./)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Muammo yuborish" })).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Yordam berdi" }));
    expect(state.helpful).toEqual([{ id: 7, helpful: true }]);
    expect(screen.getByText("Rahmat! Javob foydali deb belgilandi.")).toBeInTheDocument();
  });

  it("tavsiya bosilsa — savol yuboriladi; javob topilmasa — «Muammo yuborish»", async () => {
    state.reply = (o) => o.onSuccess?.({ id: 8, answered: false, answer: null, source: "none", remainingToday: 18 });
    render(<HelpPanel onClose={() => {}} />);
    await userEvent.click(screen.getByRole("button", { name: "Buyurtma nega tasdiq kutadi?" }));
    expect(state.asked[0]?.question).toBe("Buyurtma nega tasdiq kutadi?");
    expect(screen.getByText(/qoʻllanmada javob topilmadi/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Muammo yuborish" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Yordam berdi" })).toBeNull();
  });

  it("chegara tugasa (429) — server matni va darhol «Muammo yuborish»", async () => {
    state.reply = (o) =>
      o.onError?.(new ApiError(429, { detail: "Bugun 20 ta savol berildi — bu kunlik chegara.", code: "assistant.dailyLimit" } as never));
    render(<HelpPanel onClose={() => {}} />);
    await userEvent.type(screen.getByRole("textbox", { name: "Savolingizni yozing…" }), "Savol{Enter}");
    expect(screen.getByText("Hozir savol berib boʻlmaydi")).toBeInTheDocument();
    expect(screen.getByText(/kunlik chegara/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Muammo yuborish" })).toBeInTheDocument();
  });

  it("AI oʻchiq — savol maydoni yoʻq, darhol «Muammo yuborish»", () => {
    state.features = ["new_features"];
    render(<HelpPanel onClose={() => {}} />);
    expect(screen.getByText(/AI yordamchi hozir yoqilmagan/)).toBeInTheDocument();
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(screen.getByRole("button", { name: "Muammo yuborish" })).toBeInTheDocument();
  });

  it("yuklanish holati va juda uzun savol", async () => {
    state.pending = true;
    render(<HelpPanel onClose={() => {}} />);
    expect(screen.getByRole("status")).toHaveTextContent("Javob tayyorlanmoqda…");
    const input = screen.getByRole("textbox", { name: "Savolingizni yozing…" });
    await userEvent.click(input);
    await userEvent.paste("a".repeat(501));
    expect(screen.getByText("Savol juda uzun: koʻpi bilan 500 belgi. Qisqartiring.")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Savolni yuborish" })).toBeDisabled();
  });

  it("tavsiyalar sahifa boʻyicha", () => {
    expect(suggestionGroup("/orders/15")).toBe("orders");
    expect(suggestionGroup("/cash/close")).toBe("cash");
    expect(suggestionGroup("/receipts")).toBe("stock");
    expect(suggestionGroup("/")).toBe("default");
  });

  it("pastki tugma sahifa tugmasini yoki boshqa oynani toʻssa — topbarga oʻtadi", () => {
    const btn = document.createElement("button");
    const text = document.createElement("p");
    const doc = (under: Element[], dialog = false) =>
      ({ querySelector: () => (dialog ? text : null), elementsFromPoint: () => under }) as unknown as Document;
    expect(shouldDock(doc([btn]), 1440, 900)).toBe(true);
    expect(shouldDock(doc([text]), 1440, 900)).toBe(false);
    expect(shouldDock(doc([], true), 1440, 900)).toBe(true);
    const own = document.createElement("div");
    own.setAttribute("data-help-widget", "");
    const inner = document.createElement("button");
    own.append(inner);
    expect(shouldDock(doc([inner, text]), 1440, 900)).toBe(false);
  });
});
