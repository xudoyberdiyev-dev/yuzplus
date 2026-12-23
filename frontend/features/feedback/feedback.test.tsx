import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api/errors";
import { renderIntl as render } from "@/test/render";
import { ProblemDialog } from "./problem-button";
import { TextField } from "@/components/ui/text-field";
import { includeInScreenshot, isSensitive, isTransparent, maskClone, pageBackground, safePagePath, screenSize } from "./screenshot";

const state: { error: unknown; calls: unknown[] } = { error: null, calls: [] };

vi.mock("./api", async (orig) => {
  const real = await orig<typeof import("./api")>();
  return { ...real, useSubmitProblem: () => ({ mutate: (v: unknown) => state.calls.push(v), isPending: false, error: state.error }) };
});

beforeEach(() => {
  state.error = null;
  state.calls = [];
});

describe("TK-14 ekran rasmi: maxfiy maydonlar", () => {
  it("parol maydoni nusxada qiymatsiz va yopilgan", () => {
    const input = document.createElement("input");
    input.type = "password";
    input.value = "Maxfiy-123";
    input.setAttribute("value", "Maxfiy-123");
    expect(isSensitive(input)).toBe(true);
    maskClone(input, "black");
    expect(input.value).toBe("");
    expect(input.getAttribute("value")).toBe("");
    expect(input.style.getPropertyValue("background")).toBe("black");
    expect(input.style.getPropertyPriority("background")).toBe("important");
  });

  it("data-sensitive element matni olib tashlanadi; oddiy maydon tegilmaydi", () => {
    const box = document.createElement("div");
    box.setAttribute("data-sensitive", "");
    box.innerHTML = "<span>Token: abc</span>";
    maskClone(box, "black");
    expect(box.textContent).toBe("");
    const plain = document.createElement("input");
    plain.type = "text";
    plain.value = "Aspirin";
    maskClone(plain, "black");
    expect(plain.value).toBe("Aspirin");
    expect(isSensitive(plain)).toBe(false);
    const otp = document.createElement("input");
    otp.setAttribute("autocomplete", "one-time-code");
    expect(isSensitive(otp)).toBe(true);
  });

  it("data-screenshot-exclude rasmga kirmaydi", () => {
    const el = document.createElement("div");
    expect(includeInScreenshot(el)).toBe(true);
    el.setAttribute("data-screenshot-exclude", "");
    expect(includeInScreenshot(el)).toBe(false);
  });

  it("sahifa yoʻli soʻrov satrisiz, ekran oʻlchami", () => {
    expect(safePagePath("/orders/15?token=maxfiy#x")).toBe("/orders/15");
    expect(safePagePath("orders")).toBe("/orders");
    expect(screenSize({ innerWidth: 1440, innerHeight: 900, devicePixelRatio: 2 })).toBe("1440×900 @2x");
    expect(screenSize({ innerWidth: 390, innerHeight: 844, devicePixelRatio: 1 })).toBe("390×844");
  });
});

describe("TK-14 tekshiruv tuzatishlari", () => {
  it("koʻrsatilgan parol (type=text) ham maxfiy — nusxada boʻyaladi", async () => {
    const user = userEvent.setup();
    render(<TextField label="Parol" variant="password" value="Ochiq-parol-1" onChange={() => {}} />);
    const input = screen.getByLabelText("Parol") as HTMLInputElement;
    const toggle = screen.getAllByRole("button")[0]!;
    await user.click(toggle);
    expect(input.type).toBe("text");
    expect(isSensitive(input)).toBe(true);
    const clone = input.cloneNode(true) as HTMLInputElement;
    clone.value = input.value;
    maskClone(clone, "black");
    expect(clone.value).toBe("");
  });

  it("shaffof body foni — html foni yoki token olinadi (rasm qora chiqmasin)", () => {
    expect(isTransparent("rgba(0, 0, 0, 0)")).toBe(true);
    expect(isTransparent("transparent")).toBe(true);
    expect(isTransparent("rgb(245, 246, 248)")).toBe(false);
    document.body.style.backgroundColor = "transparent";
    document.documentElement.style.backgroundColor = "rgb(245, 246, 248)";
    expect(pageBackground()).toBe("rgb(245, 246, 248)");
    document.documentElement.style.backgroundColor = "";
    document.documentElement.style.setProperty("--color-background", "rgb(1, 2, 3)");
    expect(pageBackground()).toBe("rgb(1, 2, 3)");
    document.documentElement.style.removeProperty("--color-background");
    document.body.style.backgroundColor = "";
  });

  it("tarmoq xatosi — alohida tushunarli matn", () => {
    state.error = new TypeError("Failed to fetch");
    render(<ProblemDialog image={new Blob([])} previewUrl="blob:sinov" page="/" onClose={() => {}} />);
    expect(screen.getByRole("alert")).toHaveTextContent("Server bilan aloqa yoʻq");
  });
});

describe("TK-14 oldindan koʻrish oynasi", () => {
  const image = new Blob([new Uint8Array([0xff, 0xd8, 0xff])], { type: "image/jpeg" });

  it("rasm, sahifa koʻrinadi; «Yuborish» izoh bilan yuboradi", async () => {
    const user = userEvent.setup();
    render(<ProblemDialog image={image} previewUrl="blob:sinov" page="/orders/15" onClose={() => {}} />);
    expect(screen.getByRole("img", { name: "Joriy sahifaning ekran rasmi" })).toHaveAttribute("src", "blob:sinov");
    expect(screen.getByText("Sahifa: /orders/15")).toBeInTheDocument();
    await user.type(screen.getByLabelText("Nima boʻldi?"), "Saqlash ishlamadi");
    await user.click(screen.getByRole("button", { name: "Yuborish" }));
    expect(state.calls).toHaveLength(1);
    expect(state.calls[0]).toMatchObject({ page: "/orders/15", comment: "Saqlash ishlamadi" });
    expect(screen.getByRole("button", { name: "Bekor qilish" })).toBeInTheDocument();
  });

  it("cheklov xatosi (429) — tushunarli sarlavha va server matni", () => {
    state.error = new ApiError(429, {
      code: "feedback.tooFrequent",
      detail: "Muammo xabari hozirgina yuborildi. Bir daqiqadan keyin qayta yuboring.",
    });
    render(<ProblemDialog image={image} previewUrl="blob:sinov" page="/" onClose={() => {}} />);
    expect(screen.getByRole("alert")).toHaveTextContent("Hozir yuborib boʻlmaydi");
    expect(screen.getByRole("alert")).toHaveTextContent("Bir daqiqadan keyin qayta yuboring");
  });

  it("izoh juda uzun — yuborilmaydi", async () => {
    const user = userEvent.setup();
    render(<ProblemDialog image={image} previewUrl="blob:sinov" page="/" onClose={() => {}} />);
    const box = screen.getByLabelText("Nima boʻldi?");
    await user.click(box);
    await user.paste("a".repeat(501));
    expect(screen.getByText(/Izoh juda uzun/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Yuborish" })).toBeDisabled();
    expect(state.calls).toHaveLength(0);
  });
});
