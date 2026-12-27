import { screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { SupportSessionBar } from "./support-session-banner";

function renderBar(expiresAt: string, onExit = vi.fn()) {
  render(
    <SupportSessionBar
      info={{ active: true, companyName: "Shifo-Nur Farm", adminName: "Dilshod Karimov", expiresAt }}
      now={Date.parse("2026-12-27T10:00:00Z")}
      onExit={onExit}
    />,
  );
  return onExit;
}

describe("SupportSessionBar", () => {
  it("shows company, read-only mode, minutes left and exit", () => {
    const onExit = renderBar("2026-12-27T10:59:00Z");
    const bar = screen.getByTestId("support-session-bar");
    expect(bar).toHaveTextContent("Siz «Shifo-Nur Farm» kompaniyasini yordam xizmati sifatida koʻryapsiz");
    expect(bar).toHaveTextContent("Faqat koʻrish");
    expect(bar).toHaveTextContent("59 daq qoldi");
    expect(bar).toHaveTextContent("Dilshod Karimov");
    expect(bar).toHaveAttribute("data-tone", "warning");
    screen.getByRole("button", { name: "Chiqish" }).click();
    expect(onExit).toHaveBeenCalled();
  });

  it("turns danger in the last minutes", () => {
    renderBar("2026-12-27T10:04:00Z");
    expect(screen.getByTestId("support-session-bar")).toHaveAttribute("data-tone", "danger");
  });
});
