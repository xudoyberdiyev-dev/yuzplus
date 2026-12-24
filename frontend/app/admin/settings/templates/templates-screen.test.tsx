import { screen } from "@testing-library/react";
import type { ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import type { MessageTemplateList } from "@/features/platform/messages";
import { TemplatesScreen } from "./templates-screen";

const list: MessageTemplateList = {
  autoSend: false,
  channelStates: [{ channel: "SMS", state: "NOT_CONNECTED" }],
  templates: [],
};

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "egasi", permissions: ["settings.manage"] } }),
  };
});
vi.mock("@/features/platform/messages", async (orig) => {
  const real = await orig<typeof import("@/features/platform/messages")>();
  return { ...real, useMessageTemplates: () => ({ isError: false, data: list, refetch: vi.fn() }) };
});

describe("SA4 shablonlar roʻyxati", () => {
  it("shablon yoʻq — boʻsh holat", () => {
    render(<TemplatesScreen />);
    expect(screen.getByRole("heading", { name: "Shablonlar yoʻq" })).toBeInTheDocument();
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
  });
});
