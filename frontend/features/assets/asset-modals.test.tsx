import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { AssetFormModal } from "./asset-modals";

const calls: { post: unknown[] } = { post: [] };

vi.mock("@/components/ui/toast", () => ({ toast: vi.fn() }));
vi.mock("@/features/auth/session", () => ({ ensureCsrf: () => Promise.resolve() }));
vi.mock("@tanstack/react-query", () => ({
  useQueryClient: () => ({ invalidateQueries: () => Promise.resolve() }),
  useQuery: () => ({ isLoading: false, data: [] }),
}));
vi.mock("@/lib/api/client", () => ({
  api: {
    POST: (_url: string, init: { body: unknown }) => {
      calls.post.push(init.body);
      return Promise.resolve({ data: { asset: { id: 1, name: "Noutbuk" } } });
    },
    PUT: vi.fn(),
  },
  unwrap: (p: Promise<{ data: unknown }>) => p.then((r) => r.data),
}));

describe("V2-M1 inventar: buyum shakli", () => {
  beforeEach(() => {
    calls.post = [];
  });

  it("boʻsh maydonlar va manfiy qiymat bilan yuborilmaydi; toʻgʻrisi — kanonik summa bilan", async () => {
    const user = userEvent.setup();
    const onSaved = vi.fn();
    render(
      <AssetFormModal
        asset={null}
        branches={[{ id: 3, name: "Toshkent" }]}
        defaultBranchId={3}
        categories={["Kompyuter"]}
        onClose={() => {}}
        onSaved={onSaved}
      />,
    );
    const save = screen.getByRole("button", { name: "Saqlash" });
    await user.click(save);
    expect(screen.getAllByText("Maydon toʻldirilmagan. Qiymatni kiriting.").length).toBe(4);
    expect(calls.post).toEqual([]);

    await user.type(screen.getByLabelText(/Inventar raqami/), "INV-1");
    await user.type(screen.getByLabelText(/^Nomi/), "Noutbuk");
    await user.type(screen.getByLabelText(/^Toifa/), "Kompyuter");
    const cost = screen.getByLabelText(/^Qiymati/);
    await user.type(cost, "-5");
    await user.click(save);
    expect(screen.getByText("Summa notoʻgʻri. Faqat raqam, masalan 1 250 000,00.")).toBeInTheDocument();
    expect(calls.post).toEqual([]);

    await user.clear(cost);
    await user.type(cost, "1 250 000,5");
    await user.click(save);
    expect(calls.post).toHaveLength(1);
    expect(calls.post[0]).toMatchObject({ invNumber: "INV-1", name: "Noutbuk", category: "Kompyuter", cost: "1250000.50", branchId: 3 });
    expect(onSaved).toHaveBeenCalledWith(1);
  });
});
