import { fireEvent, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl } from "@/test/render";
import { InvoiceFormsMenu } from "./invoice-forms";

const files = vi.hoisted(() => ({ openFile: vi.fn(), downloadFile: vi.fn() }));
const pref = vi.hoisted(() => ({ value: "ask" }));
vi.mock("@/lib/files", () => files);
vi.mock("@/features/auth/can", () => ({ can: () => true }));
vi.mock("@/features/auth/session", () => ({ useMe: () => ({ data: { id: 1 } }), ensureCsrf: vi.fn() }));
vi.mock("./fefo-invoice-pref", async (original) => ({ ...(await original<object>()), useFefoPref: () => pref.value }));
vi.mock("./fefo-question", () => ({
  FefoQuestionBody: () => null,
  useFefoChoice: vi.fn(),
  FefoQuestionModal: ({ onChoose }: { onChoose: (fefo: boolean) => void }) => <button onClick={() => onChoose(true)}>FEFO bilan</button>,
}));

describe("Ommaviy fakturalar menyusi", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    pref.value = "ask";
    renderIntl(<InvoiceFormsMenu orderIds={[4, 5]} />);
    fireEvent.click(screen.getByRole("button"));
  });

  it("PDF — yangi oynada ochiladi, yuklab olinmaydi", () => {
    fireEvent.click(screen.getByRole("menuitem", { name: "Фактура Для клиента №1 · PDF" }));
    expect(files.openFile).toHaveBeenCalledExactlyOnceWith("/api/orders/invoice-forms/CLIENT1/pdf?ids=4,5");
    expect(files.downloadFile).not.toHaveBeenCalled();
  });

  it.each([
    ["PDF", "pdf", files.openFile, files.downloadFile],
    ["Excel", "xlsx", files.downloadFile, files.openFile],
  ])("FEFO savolidan keyin ham format saqlanadi: %s", (label, ext, used, unused) => {
    fireEvent.click(screen.getByRole("menuitem", { name: `Фактура для склада · ${label}` }));
    expect(used).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "FEFO bilan" }));
    expect(used).toHaveBeenCalledExactlyOnceWith(`/api/orders/invoice-forms/WAREHOUSE/${ext}?ids=4,5&fefo=true`);
    expect(unused).not.toHaveBeenCalled();
  });
});
