import { screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { SupportAccessView, type SupportAccessState } from "./support-access-card";

const NOW = Date.parse("2026-12-27T10:00:00Z");

function state(active: boolean): SupportAccessState {
  return {
    active: active
      ? { id: 7, grantedByName: "Rustam Xolmatov", grantedAt: "2026-12-27T09:30:00Z", expiresAt: "2026-12-27T10:30:00Z" }
      : undefined,
    grants: [],
    sessions: [
      {
        id: 3,
        adminName: "Dilshod Karimov",
        reason: "Qoldiq notoʻgʻri",
        startedAt: "2026-12-27T09:35:00Z",
        lastSeenAt: "2026-12-27T09:40:00Z",
        endedAt: "2026-12-27T09:50:00Z",
        endReason: "LOGOUT",
        requestCount: 1240,
        deniedCount: 2,
      },
    ],
  };
}

describe("SupportAccessView", () => {
  it("offers a one-hour grant when none is active", () => {
    const onGrant = vi.fn();
    render(<SupportAccessView state={state(false)} now={NOW} busy={false} onGrant={onGrant} onRevoke={vi.fn()} />);
    expect(screen.getByText("Ruxsat berilmagan")).toBeInTheDocument();
    screen.getByRole("button", { name: "Ruxsat berish (1 soat)" }).click();
    expect(onGrant).toHaveBeenCalled();
    expect(screen.getByText("Dilshod Karimov")).toBeInTheDocument();
    expect(screen.getByText(/Chiqdi/)).toBeInTheDocument();
    expect(screen.getByTestId("support-access").textContent).toContain("1\u00a0240");
  });

  it("shows the active grant with time left and allows revoking", () => {
    const onRevoke = vi.fn();
    render(<SupportAccessView state={state(true)} now={NOW} busy={false} onGrant={vi.fn()} onRevoke={onRevoke} />);
    expect(screen.getByTestId("support-access-active")).toHaveTextContent("30 daq qoldi");
    expect(screen.getByTestId("support-access-active")).toHaveTextContent("Rustam Xolmatov");
    screen.getByRole("button", { name: "Ruxsatni bekor qilish" }).click();
    expect(onRevoke).toHaveBeenCalled();
    expect(screen.queryByRole("button", { name: "Ruxsat berish (1 soat)" })).toBeNull();
  });
});
