import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { configure, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api/errors";
import { renderIntl } from "@/test/render";
import { CertificatesPage } from "./certificates-page";

// CI va muhitda 2 yadro: birinchi render 1 s dan oshishi mumkin
configure({ asyncUtilTimeout: 5000 });
vi.setConfig({ testTimeout: 20_000 });

const h = vi.hoisted(() => ({
  me: {} as { permissions: string[]; features: string[]; modules: string[] },
  replace: vi.fn(),
  get: vi.fn(),
  post: vi.fn(),
}));

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: h.replace }),
  usePathname: () => "/certificates",
  useSearchParams: () => new URLSearchParams(),
}));
vi.mock("@/components/ui/toast", () => ({ toast: vi.fn() }));
vi.mock("@/features/auth/session", () => ({
  ensureCsrf: () => Promise.resolve(),
  useMe: () => ({ data: h.me }),
  useScopeBranchId: () => null,
}));
vi.mock("@/features/qty/use-qty-scale", () => ({ useQtyScale: () => ({ of: () => 0 }) }));
vi.mock("@/lib/api/client", async () => ({
  ApiError: (await import("@/lib/api/errors")).ApiError,
  api: { GET: h.get, POST: h.post },
  unwrap: (p: Promise<unknown>) => p,
}));

const cert = {
  id: 90,
  number: "UZ-23-097180",
  issuer: "Sinov markazi",
  issuedOn: "2025-01-10",
  validUntil: "2027-01-14",
  daysLeft: 18,
  fileName: "loratadin.pdf",
  contentType: "application/pdf",
  sizeBytes: 1_258_291,
  uploadedBy: "Olim Omborov",
  uploadedAt: "2026-12-01T05:00:00Z",
};
const base = { productCode: "P", bonus: false, expiryDate: "2028-11-30", docType: "KR", docNumber: "BY-TSH-000412", docDate: "2026-12-24" };
const rows = [
  { ...base, batchId: 11, productId: 1, productName: "Paratsetamol", batchNumber: "PR-2611", qty: 1240, status: "NONE" },
  { ...base, batchId: 12, productId: 2, productName: "Loratadin", batchNumber: "LR-1180", qty: 540, status: "EXPIRING", certificate: cert },
];
const page = { items: rows, total: 2, page: 0, size: 25, counts: { all: 2, none: 1, expiring: 1, expired: 0, ok: 0 } };

function answer(url: string): Promise<unknown> {
  if (url === "/api/certificates") return Promise.resolve(page);
  if (url.endsWith("/options")) return Promise.resolve({ warehouses: [{ id: 3, name: "Markaziy ombor" }], suppliers: [] });
  if (url.endsWith("/products/{productId}/batches"))
    return Promise.resolve([
      { batchId: 11, number: "PR-2611", bonus: false, expiryDate: "2028-11-30", qty: 1240, status: "NONE" },
      { batchId: 13, number: "PR-2612", bonus: false, expiryDate: "2028-12-31", qty: 5, status: "OK", certificateNumber: "UZ-OLD" },
    ]);
  if (url.endsWith("/batches/{batchId}"))
    return Promise.resolve({
      row: rows[1],
      batches: ["LR-1180", "LR-1181"],
      history: [{ certificate: { ...cert, id: 80, number: "UZ-20-1" }, replacedAt: "2026-12-01T05:00:00Z", replacedBy: "Olim Omborov" }],
    });
  return Promise.reject(new Error(url));
}

const show = () =>
  renderIntl(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <CertificatesPage />
    </QueryClientProvider>,
  );

describe("SERT «Sertifikatlar» sahifasi", () => {
  beforeEach(() => {
    h.me = { permissions: ["stock.view", "certificates.manage"], features: ["new_features"], modules: ["mod_pharma"] };
    h.replace.mockReset();
    h.post.mockReset();
    h.get.mockReset();
    h.get.mockImplementation(answer);
  });

  it("kalit, modul yoki ruxsat yoʻq — «Ruxsat yoʻq», API chaqirilmaydi", () => {
    const full = h.me;
    for (const me of [
      { ...full, features: [] },
      { ...full, modules: ["mod_marking"] },
      { ...full, permissions: ["certificates.manage"] },
    ]) {
      h.me = me;
      const { unmount } = show();
      expect(screen.getByText("Ruxsat yoʻq")).toBeInTheDocument();
      unmount();
    }
    expect(h.get).not.toHaveBeenCalled();
  });

  it("qatorlar: holat, qolgan kun, raqam; sertifikatsizda «Yuklash», borida «Koʻrish»", async () => {
    show();
    const none = await screen.findByRole("row", { name: /PR-2611/ });
    expect(within(none).getAllByText("Sertifikat yoʻq").length).toBeGreaterThan(0);
    expect(within(none).getByRole("button", { name: /^Yuklash/ })).toBeInTheDocument();
    const near = screen.getByRole("row", { name: /LR-1180/ });
    expect(within(near).getAllByText("18 kun qoldi").length).toBeGreaterThan(0);
    expect(within(near).getByText("№ UZ-23-097180")).toBeInTheDocument();
    expect(within(near).getByRole("button", { name: /^Koʻrish/ })).toBeInTheDocument();
    expect(screen.getByRole("tab", { name: /Sertifikat yoʻq/ })).toHaveTextContent("1");
    // Standart soʻrov: faqat omborda bor
    expect(h.get.mock.calls.find(([u]) => u === "/api/certificates")?.[1].params.query).toMatchObject({
      tab: "ALL",
      inStock: true,
      page: 0,
    });
  });

  it("yuklash ruxsati yoʻq — yuklash tugmalari umuman yoʻq, koʻrish bor", async () => {
    h.me = { ...h.me, permissions: ["stock.view"] };
    show();
    await screen.findByRole("row", { name: /LR-1180/ });
    expect(screen.queryByRole("button", { name: /yuklash/i })).toBeNull();
    await userEvent.click(screen.getByRole("button", { name: /^Koʻrish/ }));
    expect(await screen.findByText("LR-1180, LR-1181")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Almashtirish" })).toBeNull();
  });

  it("koʻrish: maʼlumot, fayl havolalari va oldingi sertifikat", async () => {
    show();
    await userEvent.click(await screen.findByRole("button", { name: /^Koʻrish/ }));
    const dlg = await screen.findByRole("dialog");
    expect(await within(dlg).findByText("№ UZ-20-1")).toBeInTheDocument();
    expect(
      within(dlg)
        .getAllByRole("link", { name: "Ochish" })
        .map((a) => a.getAttribute("href")),
    ).toEqual(["/api/certificates/90/file", "/api/certificates/80/file"]);
    expect(within(dlg).getByRole("button", { name: "Almashtirish" })).toBeInTheDocument();
  });

  it("yuklash: qatordan dori va partiya tanlangan; boʻsh — xato; toʻgʻri — bitta soʻrov; server xatosi koʻrinadi", async () => {
    const user = userEvent.setup();
    show();
    await user.click(await screen.findByRole("button", { name: /^Yuklash/ }));
    const dlg = await screen.findByRole("dialog");
    expect(within(dlg).getByText("Paratsetamol")).toBeInTheDocument();
    expect(within(dlg).getByText("PR-2611")).toBeInTheDocument();
    const save = within(dlg).getByRole("button", { name: "Saqlash" });
    await user.click(save);
    expect(within(dlg).getByText("Fayl tanlanmagan. Sertifikat faylini yuklang.")).toBeInTheDocument();
    expect(h.post).not.toHaveBeenCalled();

    // Partiya tanlanmagan boʻlsa — izohda son yoʻq
    await user.click(within(dlg).getByRole("button", { name: /PR-2611/ }));
    expect(within(dlg).getByText(/^Sertifikat tanlangan partiyalarga biriktiriladi/)).toBeInTheDocument();
    await user.click(within(dlg).getByRole("combobox", { name: "Partiyalar" }));
    await user.click(await within(dlg).findByRole("option", { name: /PR-2611/ }));
    await user.keyboard("{Escape}");

    // Ikkinchi partiyada sertifikat bor — ogohlantirish
    await user.click(within(dlg).getByRole("combobox", { name: "Partiyalar" }));
    await user.click(await within(dlg).findByRole("option", { name: /PR-2612/ }));
    await user.keyboard("{Escape}");
    expect(within(dlg).getByText(/eskisi tarixga oʻtadi: № UZ-OLD\./)).toBeInTheDocument();
    expect(within(dlg).getByText(/tanlangan 2 ta partiyaga biriktiriladi/)).toBeInTheDocument();

    await user.type(within(dlg).getByLabelText(/^Sertifikat raqami/), "UZ-24-118611");
    await user.type(within(dlg).getByLabelText(/^Kim bergan/), "Sinov markazi");
    await user.type(within(dlg).getByLabelText(/^Berilgan sana/), "10122025");
    await user.type(within(dlg).getByLabelText(/^Amal qilish muddati/), "10122035");
    const input = within(dlg).getByTestId("certificate-file");
    await user.upload(input, new File(["%PDF-1.4"], "sert.pdf", { type: "application/pdf" }));
    expect(within(dlg).getByText("sert.pdf")).toBeInTheDocument();

    h.post.mockRejectedValueOnce(new ApiError(400, { detail: "Fayl turi mos emas (server)." }));
    await user.click(save);
    expect(await within(dlg).findByText("Fayl turi mos emas (server).")).toBeInTheDocument();

    h.post.mockResolvedValueOnce({ id: 1 });
    await user.click(save);
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    const fd = h.post.mock.calls[1]![1].bodySerializer() as FormData;
    expect(fd.getAll("batchId")).toEqual(["11", "13"]);
    expect(fd.get("issuedOn")).toBe("2025-12-10");
  });

  it("xato va boʻsh holatlar", async () => {
    h.get.mockImplementation((u: string) => (u === "/api/certificates" ? Promise.reject(new ApiError(500, {})) : answer(u)));
    const { unmount } = show();
    expect(await screen.findByRole("button", { name: "Qayta urinish" })).toBeInTheDocument();
    unmount();
    h.get.mockImplementation((u: string) =>
      u === "/api/certificates"
        ? Promise.resolve({ ...page, items: [], total: 0, counts: { all: 0, none: 0, expiring: 0, expired: 0, ok: 0 } })
        : answer(u),
    );
    show();
    expect(await screen.findByText("Partiyalar hali yoʻq")).toBeInTheDocument();
  });
});
