import { act, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { FileLink, FileMessages } from "@/components/ui/file-link";
import { Toaster, toastStore } from "@/components/ui/toast";
import { renderIntl } from "@/test/render";
import { downloadFile, fileNameFrom, openFile, retryAfterSeconds } from "./files";

const PDF = "/api/orders/7/invoice/pdf";
const XLSX = "/api/products/export";

function fakeWindow() {
  const win = {
    closed: false,
    opener: window as unknown,
    document: document.implementation.createHTMLDocument(""),
    location: { href: "about:blank", replace: vi.fn() },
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
    win.closed = true; // ochilayotgan oynalar roʻyxati testlar orasida taʼsir qilmasin
    act(() => toastStore.reset());
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("429: toastda Retry-After soniyasi — xom JSON koʻrinmaydi", async () => {
    fetchMock.mockResolvedValue(problem(429, { detail: "Bir daqiqadan keyin", code: "error.tooManyRequests" }, { "Retry-After": "42" }));
    await act(() => downloadFile(XLSX));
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

  it("503: texnik ishlar — alohida sarlavha, Wrench ikonka, Retry-After boʻyicha nima qilish kerak", async () => {
    fetchMock.mockResolvedValueOnce(new Response("<html>Bad gateway</html>", { status: 503, headers: { "Retry-After": "30" } }));
    await act(() => downloadFile(XLSX));
    let alert = screen.getByRole("alert");
    expect(alert).toHaveTextContent("Xizmat vaqtincha ishlamayapti");
    expect(alert).toHaveTextContent("30 soniyadan keyin qayta urining.");
    expect(alert).not.toHaveTextContent("Fayl soʻrovlari juda koʻp");
    expect(alert.querySelector(".lucide-wrench")).not.toBeNull();
    act(() => toastStore.reset());
    // Uzoq texnik ishlar — daqiqada, yuqoriga yaxlitlab
    fetchMock.mockResolvedValueOnce(new Response("", { status: 503, headers: { "Retry-After": "3540" } }));
    await act(() => downloadFile(XLSX));
    expect(screen.getByRole("alert")).toHaveTextContent("Taxminan 59 daqiqadan keyin qayta urining.");
    act(() => toastStore.reset());
    fetchMock.mockResolvedValueOnce(new Response("", { status: 503 }));
    await act(() => downloadFile(XLSX));
    expect(screen.getByRole("alert")).toHaveTextContent("Bir necha daqiqadan keyin qayta urining.");
    act(() => toastStore.reset());
    // Server matni (texnik ishlar tugash vaqti bilan) — ustun
    fetchMock.mockResolvedValueOnce(
      problem(503, { detail: "Texnik ishlar 18:30 gacha.", code: "maintenance.active" }, { "Retry-After": "600" }),
    );
    await act(() => downloadFile(XLSX));
    alert = screen.getByRole("alert");
    expect(alert).toHaveTextContent("Xizmat vaqtincha ishlamayapti");
    expect(alert).toHaveTextContent("Texnik ishlar 18:30 gacha.");
    expect(saved).toEqual([]);
  });

  it("401/403: server matni, u boʻlmasa — nima qilish kerakligi", async () => {
    fetchMock.mockResolvedValueOnce(new Response("", { status: 401 }));
    await act(() => downloadFile(XLSX));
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
    await act(() => downloadFile(XLSX));
    expect(screen.getByRole("alert")).toHaveTextContent("Server bilan aloqa yoʻq");
  });

  it("PDF: oyna haqiqiy manzilga ochiladi — fetch va blob yoʻq (bitta soʻrov, nom server bergani)", async () => {
    await act(() => openFile(PDF));
    expect(open).toHaveBeenCalledExactlyOnceWith(PDF, "_blank");
    expect(win.opener).toBeNull();
    expect(fetchMock).not.toHaveBeenCalled();
    expect(create).not.toHaveBeenCalled();
  });

  it("PDF: yuklanayotganda takror bosish — oʻsha oyna; hujjat ochilgan, yopilgan yoki vaqt oʻtgan boʻlsa — yangi soʻrov", async () => {
    vi.useFakeTimers();
    await act(() => openFile("/api/a/pdf"));
    await act(() => openFile("/api/a/pdf"));
    expect(open).toHaveBeenCalledTimes(1);
    expect(win.focus).toHaveBeenCalledTimes(1);
    win.location.href = "http://localhost/api/a/pdf";
    await act(() => openFile("/api/a/pdf"));
    expect(open).toHaveBeenCalledTimes(2);
    win.location.href = "about:blank";
    win.closed = true;
    await act(() => openFile("/api/a/pdf"));
    expect(open).toHaveBeenCalledTimes(3);
    win.closed = false;
    vi.advanceTimersByTime(10_000);
    await act(() => openFile("/api/a/pdf"));
    expect(open).toHaveBeenCalledTimes(4);
  });

  it("popup bloklangan — nomi bilan yuklab olinadi", async () => {
    open.mockReturnValueOnce(null);
    fetchMock.mockResolvedValueOnce(file("application/pdf", 'inline; filename="A.pdf"'));
    await act(() => openFile(PDF));
    expect(saved).toEqual(["A.pdf"]);
  });

  it("oldin saqlash: oyna bosish paytida ochiladi, saqlangach haqiqiy manzilga oʻtadi", async () => {
    const before = vi.fn(async () => {
      expect(open).toHaveBeenCalledExactlyOnceWith("", "_blank");
      expect(win.location.replace).not.toHaveBeenCalled();
    });
    await act(() => openFile("/api/b/pdf", before));
    expect(before).toHaveBeenCalledTimes(1);
    expect(win.location.replace).toHaveBeenCalledExactlyOnceWith("/api/b/pdf");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("PDF koʻruvchi yoʻq: saqlashdan keyin yuklab olinadi, boʻsh oyna ochilmaydi", async () => {
    vi.stubGlobal("navigator", { ...navigator, pdfViewerEnabled: false });
    fetchMock.mockResolvedValueOnce(file("application/pdf", 'inline; filename="A.pdf"'));
    await act(() => openFile("/api/c/pdf", () => Promise.resolve()));
    expect(open).not.toHaveBeenCalled();
    expect(saved).toEqual(["A.pdf"]);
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

  it("oldingi ish (saqlash) yiqilsa — oyna yopiladi, fayl soʻralmaydi; foydalanuvchi oynani yopsa — hech narsa", async () => {
    await act(() => openFile("/api/d/pdf", () => Promise.reject(new Error("saqlanmadi"))));
    expect(win.close).toHaveBeenCalled();
    expect(win.location.replace).not.toHaveBeenCalled();
    win.closed = false;
    await act(() =>
      openFile("/api/d/pdf", async () => {
        win.closed = true;
      }),
    );
    expect(win.location.replace).not.toHaveBeenCalled();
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
    const pdf = screen.getByRole("link", { name: "Faktura" });
    fireEvent.click(pdf, { ctrlKey: true });
    expect(open).not.toHaveBeenCalled();
    expect(fireEvent.click(pdf)).toBe(false);
    expect(open).toHaveBeenCalledExactlyOnceWith(PDF, "_blank");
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
