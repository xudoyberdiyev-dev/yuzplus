import { act, fireEvent, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { LoginForm } from "./login-form";

const mutate = vi.fn();

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));
vi.mock("@/features/auth/login-layout", () => ({ useLoginInfo: () => ({ data: undefined }) }));
vi.mock("@/features/auth/session", () => ({
  safeNext: (n: string | null) => n ?? "/",
  useLogin: () => ({ mutate, reset: vi.fn(), error: null, isPending: false }),
}));

const REMEMBER_KEY = "yuzplus-login-remember";

function loginInput() {
  return document.getElementById("mx-login") as HTMLInputElement;
}
function passwordInput() {
  return document.querySelector<HTMLInputElement>("input[name='password']")!;
}

describe("Kirish formasi: «Loginni eslab qolish»", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    mutate.mockReset();
    window.localStorage.setItem(REMEMBER_KEY, "oldingi.xodim");
  });
  afterEach(() => {
    vi.useRealTimers();
    window.localStorage.clear();
  });

  it("maydon boʻsh va hali yozilmagan boʻlsa — eslab qolingan login qoʻyiladi", () => {
    render(<LoginForm />);
    act(() => vi.runOnlyPendingTimers());
    expect(loginInput().value).toBe("oldingi.xodim");
  });

  it("foydalanuvchi yozgandan keyin eslab qolingan login uni almashtirmaydi va forma yozilgan loginni yuboradi", () => {
    render(<LoginForm />);
    fireEvent.change(loginInput(), { target: { value: "yangi.xodim" } });
    act(() => vi.runOnlyPendingTimers());
    expect(loginInput().value).toBe("yangi.xodim");
    expect(document.activeElement).not.toBe(passwordInput());

    fireEvent.change(passwordInput(), { target: { value: "parol123" } });
    fireEvent.submit(loginInput().form!);
    expect(mutate).toHaveBeenCalledTimes(1);
    expect(mutate.mock.calls[0][0]).toEqual({ login: "yangi.xodim", password: "parol123" });
  });

  it("foydalanuvchi yozib, keyin oʻchirib tashlagan boʻlsa ham — eslab qolingan login qoʻyilmaydi", () => {
    render(<LoginForm />);
    fireEvent.change(loginInput(), { target: { value: "y" } });
    fireEvent.change(loginInput(), { target: { value: "" } });
    act(() => vi.runOnlyPendingTimers());
    expect(loginInput().value).toBe("");
  });

  it("maydonga holatdan oʻtmagan qiymat (avtotoʻldirish) tushgan boʻlsa — u saqlanadi", () => {
    render(<LoginForm />);
    // React hodisasisiz DOM qiymati (brauzer avtotoʻldirishi kabi)
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")!.set!;
    setter.call(loginInput(), "avto.xodim");
    act(() => vi.runOnlyPendingTimers());
    expect(loginInput().value).toBe("avto.xodim");
  });
});
