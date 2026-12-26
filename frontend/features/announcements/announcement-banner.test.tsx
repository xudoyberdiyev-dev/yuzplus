import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { screen, waitFor } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { AnnouncementBanner, type CompanyAnnouncement } from "./announcement-banner";

let data: CompanyAnnouncement[] = [];

vi.mock("@/lib/api/client", async (orig) => {
  const real = await orig<typeof import("@/lib/api/client")>();
  return {
    ...real,
    api: {
      GET: vi.fn(async () => ({ data, response: new Response() })),
      POST: vi.fn(async () => ({ data: undefined, response: new Response() })),
    },
    unwrap: async (p: Promise<{ data: unknown }>) => (await p).data,
  };
});

function renderBanner() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <AnnouncementBanner />
    </QueryClientProvider>,
  );
}

describe("SA6-4 ERP banneri", () => {
  it("eʼlon yoʻq — hech narsa chiqmaydi", async () => {
    data = [];
    renderBanner();
    await new Promise((r) => setTimeout(r, 20));
    expect(screen.queryByTestId("announcement-banner")).not.toBeInTheDocument();
  });

  it("matn oddiy matn sifatida (HTML ishlamaydi); yopish — faqat yopiladigan eʼlonda", async () => {
    data = [
      { id: 1, title: "<script>alert(1)</script>", body: "<b>qalin</b> matn", tone: "INFO", dismissible: true },
      { id: 2, title: "Texnik ishlar", body: "29.11 02:00–04:00", tone: "WARNING", dismissible: false },
    ];
    const { container } = renderBanner();
    await waitFor(() => expect(screen.getByTestId("announcement-banner")).toBeInTheDocument());
    expect(screen.getByText("<script>alert(1)</script>.")).toBeInTheDocument();
    expect(container.querySelector("script")).toBeNull();
    expect(container.querySelector("b")).toBeNull();
    expect(screen.getAllByRole("button", { name: "Eʼlonni yopish" })).toHaveLength(1);
    expect(screen.getByRole("alert")).toHaveTextContent("Texnik ishlar.");
  });
});
