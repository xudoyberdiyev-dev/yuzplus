import { act, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { FileLink, FileMessages } from "@/components/ui/file-link";
import { Toaster, toastStore } from "@/components/ui/toast";
import { renderIntl } from "@/test/render";
import { downloadFile, fileNameFrom, openFile, retryAfterSeconds, viewable } from "./files";

const PDF = "/api/orders/7/invoice/pdf";
const XLSX = "/api/products/export";

function fakeWindow() {
  const win = {
    closed: false,
    opener: window as unknown,
    document: document.implementation.createHTMLDocument(""),
    location: { replace: vi.fn() },
    focus: vi.fn(),
    close: vi.fn(() => {
      win.closed = true;
    }),
  };
  return win;
}

const problem = (status: number, body: unknown, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/problem+json", ...headers } });

const file = (type: string, disposition: string) =>
  new Response("%PDF-1.7", { status: 200, headers: { "Content-Type": type, "Content-Disposition": disposition } });

describe("server fayllari", () => {
  let win: ReturnType<typeof fakeWindow>;
  const fetchMock = vi.fn<typeof fetch>();
  const open = vi.fn();
  const create = vi.fn<(b: Blob) => string>(() => "blob:fayl-1");
  const revoke = vi.fn();
  /** Yuklab olish uchun bosilgan havolalar: fayl nomi. */
  let saved: string[];

  beforeEach(() => {
    win = fakeWindow();
    open.mockReset().mockReturnValue(win);
    fetchMock.mockReset();
    create.mockClear();
    revoke.mockClear();
    saved = [];
    vi.stubGlobal("fetch", fetchMock);
    vi.stubGlobal("open", open);
    URL.createObjectURL = create as typeof URL.createObjectURL;
    URL.revokeObjectURL = revoke;
    vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(function (this: HTMLAnchorElement) {
      saved.push(this.download);
    });
    renderIntl(
      <>
        <FileMessages />
        <Toaster />
        <FileLink href={XLSX} download>
          Excel
        </FileLink>
        <FileLink href={PDF}>Faktura</FileLink>
      </>,
    );
  });

  afterEach(() => {
    act(() => toastStore.reset());
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("429: oyna yopiladi, toastda Retry-After soniyasi — xom JSON koʻrinmaydi", async () => {
    fetchMock.mockResolvedValue(problem(429, { detail: "Bir daqiqadan keyin", code: "error.tooManyRequests" }, { "Retry-After": "42" }));
    await act(() => openFile(PDF));
    expect(win.close).toHaveBeenCalled();
    expect(win.location.replace).not.toHaveBeenCalled();
    const alert = screen.getByRole("alert");
    expect(alert).toHaveTextContent("Fayl soʻrovlari juda koʻp");
    expect(alert).toHaveTextContent("42 soniyadan keyin qayta urining.");
    expect(alert).not.toHaveTextContent("error.tooManyRequests");
  });

  it("429 Retry-After siz — server matni", async () => {
    fetchMock.mockResolvedValue(problem(429, { detail: "Ular tugashini kuting." }));
    await act(() => downloadFile(XLSX));
    expect(screen.getByRole("alert")).toHaveTextContent("Ular tugashini kuting.");
    expect(saved).toEqual([]);
  });

  it("401/403: server matni, u boʻlmasa — nima qilish kerakligi", async () => {
    fetchMock.mockResolvedValueOnce(new Response("", { status: 401 }));
    await act(() => openFile(PDF));
    expect(screen.getByRole("alert")).toHaveTextContent("Sessiya tugagan. Sahifani yangilab, dasturga qayta kiring.");
    act(() => toastStore.reset());
    fetchMock.mockResolvedValueOnce(new Response("<html>", { status: 403 }));
    await act(() => downloadFile(XLSX));
    expect(screen.getByRole("alert")).toHaveTextContent("Bu faylni olishga ruxsatingiz yoʻq.");
    act(() => toastStore.reset());
    fetchMock.mockResolvedValueOnce(problem(403, { detail: "Server sababi" }));
    await act(() => downloadFile(XLSX));
    expect(screen.getByRole("alert")).toHaveTextContent("Server sababi");
  });

  it("tarmoq xatosi — tushunarli matn", async () => {
    fetchMock.mockRejectedValue(new TypeError("Failed to fetch"));
    await act(() => openFile(PDF));
    expect(win.close).toHaveBeenCalled();
    expect(screen.getByRole("alert")).toHaveTextContent("Server bilan aloqa yoʻq");
  });

  it("PDF: oyna soʻrovdan OLDIN ochiladi, blob nomi bilan koʻrsatiladi, oyna yopilgach URL boʻshatiladi", async () => {
    vi.useFakeTimers();
    fetchMock.mockImplementation(async () => {
      expect(open).toHaveBeenCalledTimes(1);
      return file("application/pdf", 'inline; filename="HF-000012.pdf"');
    });
    await act(() => openFile(PDF));
    expect(win.opener).toBeNull();
    expect(win.location.replace).toHaveBeenCalledWith("blob:fayl-1");
    expect((create.mock.calls[0]?.[0] as File).name).toBe("HF-000012.pdf");
    vi.advanceTimersByTime(60_000);
    expect(revoke).not.toHaveBeenCalled();
    win.closed = true;
    vi.advanceTimersByTime(2_000);
    expect(revoke).toHaveBeenCalledWith("blob:fayl-1");
    expect(vi.getTimerCount()).toBe(0);
  });

  it("popup bloklangan yoki HTML/SVG — ochilmaydi, nomi bilan yuklab olinadi", async () => {
    open.mockReturnValueOnce(null);
    fetchMock.mockResolvedValueOnce(file("application/pdf", 'inline; filename="A.pdf"'));
    await act(() => openFile(PDF));
    fetchMock.mockResolvedValueOnce(file("image/svg+xml", 'inline; filename="b.svg"'));
    await act(() => openFile(PDF));
    expect(win.location.replace).not.toHaveBeenCalled();
    expect(win.close).toHaveBeenCalled();
    expect(saved).toEqual(["A.pdf", "b.svg"]);
    expect(viewable("text/html")).toBe(false);
    expect(viewable("application/pdf;charset=UTF-8")).toBe(true);
  });

  it("yuklab olish: nom Content-Disposition dan, URL boʻshatiladi, takror bosish bitta soʻrov", async () => {
    vi.useFakeTimers();
    let answer: (r: Response) => void = () => undefined;
    fetchMock.mockReturnValue(new Promise((r) => (answer = r)));
    const first = downloadFile(XLSX);
    await downloadFile(XLSX);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    act(() => void vi.advanceTimersByTime(1_000));
    expect(screen.getByRole("status")).toHaveTextContent("Fayl tayyorlanmoqda…");
    answer(file("application/vnd.ms-excel", "attachment; filename*=UTF-8''to%CA%BBlovlar.xlsx"));
    await act(() => first);
    expect(screen.queryByRole("status")).toBeNull();
    expect(saved).toEqual(["toʻlovlar.xlsx"]);
    vi.advanceTimersByTime(10_000);
    expect(revoke).toHaveBeenCalledWith("blob:fayl-1");
  });

  it("foydalanuvchi oynani yopsa — xabar yoʻq; oldingi ish (saqlash) yiqilsa — fayl soʻralmaydi", async () => {
    fetchMock.mockImplementation(async () => {
      win.closed = true;
      return problem(429, {});
    });
    await act(() => openFile(PDF));
    expect(screen.queryByRole("alert")).toBeNull();
    win.closed = false;
    fetchMock.mockClear();
    await act(() => openFile(PDF, () => Promise.reject(new Error("saqlanmadi"))));
    expect(win.close).toHaveBeenCalled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("FileLink: oddiy bosish — yordamchi orqali, Ctrl bilan — brauzer oʻzi", async () => {
    fetchMock.mockResolvedValue(problem(429, {}, { "Retry-After": "5" }));
    const link = screen.getByRole("link", { name: "Excel" });
    expect(link).toHaveAttribute("href", XLSX);
    expect(fireEvent.click(link)).toBe(false);
    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent("5 soniyadan keyin"));
    expect(open).not.toHaveBeenCalled();
    fetchMock.mockClear();
    fireEvent.click(screen.getByRole("link", { name: "Faktura" }), { ctrlKey: true });
    expect(fetchMock).not.toHaveBeenCalled();
  });
});

describe("sarlavhalar", () => {
  it("Retry-After: soniya, sana, yoʻq", () => {
    const now = Date.parse("2026-12-28T06:00:00Z");
    expect(retryAfterSeconds("30")).toBe(30);
    expect(retryAfterSeconds("0")).toBe(1);
    expect(retryAfterSeconds("Mon, 28 Dec 2026 06:00:12 GMT", now)).toBe(12);
    expect(retryAfterSeconds(null)).toBeNull();
    expect(retryAfterSeconds("keyin")).toBeNull();
  });

  it("fayl nomi", () => {
    expect(fileNameFrom("attachment; filename=\"a.xlsx\"; filename*=UTF-8''b%20c.xlsx", "x")).toBe("b c.xlsx");
    expect(fileNameFrom("inline", "x")).toBe("x");
  });
});
