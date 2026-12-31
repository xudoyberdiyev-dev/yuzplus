import { act, fireEvent } from "@testing-library/react";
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

  it("foydalanuvchi Login maydoniga kirgan (hali yozmagan) boʻlsa — eslab qolingan login qoʻyilmaydi, fokus koʻchmaydi", () => {
    render(<LoginForm />);
    // Maydonga bosildi, lekin birinchi harf hali kelmadi (e2e: Playwright `fill` — avval focus, keyin insertText)
    act(() => loginInput().focus());
    act(() => vi.runOnlyPendingTimers());
    expect(loginInput().value).toBe("");
    expect(document.activeElement).toBe(loginInput());

    fireEvent.change(loginInput(), { target: { value: "ceo" } });
    fireEvent.change(passwordInput(), { target: { value: "parol123" } });
    fireEvent.submit(loginInput().form!);
    expect(mutate.mock.calls[0][0]).toEqual({ login: "ceo", password: "parol123" });
  });

  it("foydalanuvchi avval Parol maydoniga kirgan boʻlsa — login qoʻyiladi, fokus Parolda qoladi", () => {
    render(<LoginForm />);
    act(() => passwordInput().focus());
    act(() => vi.runOnlyPendingTimers());
    expect(loginInput().value).toBe("oldingi.xodim");
    expect(document.activeElement).toBe(passwordInput());
  });

  it("hech qaysi maydon tanlanmagan boʻlsa — eslab qolingan login bilan fokus Parolga oʻtadi", () => {
    render(<LoginForm />);
    act(() => vi.runOnlyPendingTimers());
    expect(document.activeElement).toBe(passwordInput());
  });
});

describe("Kirish formasi: «Loginni eslab qolish» standarti", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    mutate.mockReset();
    window.localStorage.clear();
  });
  afterEach(() => {
    vi.useRealTimers();
    window.localStorage.clear();
  });

  function rememberBox() {
    return document.querySelector<HTMLInputElement>("input[type='checkbox']")!;
  }

  it("saqlangan login yoʻq — belgicha oʻchiq, kirishda login saqlanmaydi", () => {
    render(<LoginForm />);
    act(() => vi.runOnlyPendingTimers());
    expect(rememberBox().checked).toBe(false);
    expect(loginInput().value).toBe("");
    fireEvent.change(loginInput(), { target: { value: "yangi.xodim" } });
    fireEvent.change(passwordInput(), { target: { value: "parol123" } });
    fireEvent.submit(loginInput().form!);
    act(() => mutate.mock.calls[0][1].onSuccess({ mustChangePassword: false }));
    expect(window.localStorage.getItem(REMEMBER_KEY)).toBeNull();
  });

  it("saqlangan login bor — belgicha avvalgidek yoqilgan va login saqlanib qoladi", () => {
    window.localStorage.setItem(REMEMBER_KEY, "oldingi.xodim");
    render(<LoginForm />);
    act(() => vi.runOnlyPendingTimers());
    expect(rememberBox().checked).toBe(true);
    fireEvent.change(passwordInput(), { target: { value: "parol123" } });
    fireEvent.submit(loginInput().form!);
    act(() => mutate.mock.calls[0][1].onSuccess({ mustChangePassword: false }));
    expect(window.localStorage.getItem(REMEMBER_KEY)).toBe("oldingi.xodim");
  });

  it("belgicha yoqilsa — login saqlanadi", () => {
    render(<LoginForm />);
    act(() => vi.runOnlyPendingTimers());
    fireEvent.click(rememberBox());
    fireEvent.change(loginInput(), { target: { value: "yangi.xodim" } });
    fireEvent.change(passwordInput(), { target: { value: "parol123" } });
    fireEvent.submit(loginInput().form!);
    act(() => mutate.mock.calls[0][1].onSuccess({ mustChangePassword: false }));
    expect(window.localStorage.getItem(REMEMBER_KEY)).toBe("yangi.xodim");
  });
});
