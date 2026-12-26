import { QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { makeQueryClient } from "@/lib/api/query-client";
import { renderIntl as render } from "@/test/render";
import { LegalGate } from "./legal-gate";

const GET = vi.fn();
const POST = vi.fn();
vi.mock("@/lib/api/client", async (orig) => ({
  ...(await orig<typeof import("@/lib/api/client")>()),
  api: { GET: (...a: unknown[]) => GET(...a), POST: (...a: unknown[]) => POST(...a) },
}));
vi.mock("@/features/auth/session", () => ({ ensureCsrf: async () => {} }));

const doc = (blocking: boolean) => ({
  id: 7,
  kind: "OFFER",
  version: "2.2",
  effectiveOn: "2027-01-01",
  blocking,
  changes: ["Narxlar boʻlimi aniqlashtirildi"],
  body: "Oferta matni",
});

function renderGate(admin: boolean) {
  return render(
    <QueryClientProvider client={makeQueryClient()}>
      <LegalGate admin={admin} fullName="Jasur Toshmatov">
        <p>ERP</p>
      </LegalGate>
    </QueryClientProvider>,
  );
}

afterEach(() => {
  GET.mockReset();
  POST.mockReset();
  window.sessionStorage.clear();
});

describe("SA6-6: LegalGate", () => {
  it("versiya yoʻq — oyna chiqmaydi; administrator boʻlmasa soʻrov ham yoʻq", async () => {
    GET.mockResolvedValue({ data: [], response: new Response() });
    renderGate(true);
    await waitFor(() => expect(GET).toHaveBeenCalled());
    expect(screen.getByText("ERP")).toBeInTheDocument();
    expect(screen.queryByTestId("legal-modal")).not.toBeInTheDocument();

    GET.mockClear();
    renderGate(false);
    expect(GET).not.toHaveBeenCalled();
  });

  it("kuchga kirgunicha «Keyinroq» bilan yopiladi", async () => {
    GET.mockResolvedValue({ data: [doc(false)], response: new Response() });
    renderGate(true);
    await waitFor(() => expect(screen.getByTestId("legal-modal")).toBeInTheDocument());
    expect(screen.getByText("Narxlar boʻlimi aniqlashtirildi")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Keyinroq" }));
    await waitFor(() => expect(screen.queryByTestId("legal-modal")).not.toBeInTheDocument());
  });

  it("kuchga kirgach «Keyinroq» va yopish yoʻq; qabul qilinsa — oyna yopiladi", async () => {
    GET.mockResolvedValueOnce({ data: [doc(true)], response: new Response() });
    POST.mockResolvedValue({ data: undefined, response: new Response(null, { status: 200 }) });
    renderGate(true);
    await waitFor(() => expect(screen.getByTestId("legal-modal")).toBeInTheDocument());
    expect(screen.queryByRole("button", { name: "Keyinroq" })).not.toBeInTheDocument();
    GET.mockResolvedValue({ data: [], response: new Response() });
    fireEvent.click(screen.getByRole("button", { name: "Qabul qilaman" }));
    await waitFor(() => expect(POST).toHaveBeenCalledWith("/api/legal/{id}/accept", { params: { path: { id: 7 } } }));
    await waitFor(() => expect(screen.queryByTestId("legal-modal")).not.toBeInTheDocument());
  });
});
