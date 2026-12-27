import { screen } from "@testing-library/react";
import type { ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import AdminNotFound from "./not-found";

vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock("@/features/platform/api", () => ({ usePlatformMe: () => ({ data: { login: "egasi", permissions: [] } }) }));

describe("platforma 404", () => {
  it("oʻzbekcha «topilmadi» holati va qaytish havolasi", () => {
    render(<AdminNotFound />);
    expect(screen.getByRole("heading", { name: "Sahifa topilmadi" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Kompaniyalarga qaytish" })).toHaveAttribute("href", "/admin/companies");
  });
});
