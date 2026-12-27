import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { screen } from "@testing-library/react";
import type { ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { renderIntl as render } from "@/test/render";
import { StaffScreen } from "./staff-screen";

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));
vi.mock("@/features/platform/platform-shell", () => ({ PlatformPage: ({ children }: { children: ReactNode }) => <div>{children}</div> }));

const idle = { isPending: false, mutate: vi.fn() };

vi.mock("@/features/platform/api", async (orig) => {
  const real = await orig<typeof import("@/features/platform/api")>();
  return {
    ...real,
    usePlatformMe: () => ({ isSuccess: true, isError: false, data: { login: "dilshod", permissions: ["staff.manage"] } }),
    useStaff: () => ({
      isError: false,
      data: {
        staff: [
          {
            accountId: 1,
            login: "dilshod",
            fullName: "Dilshod Karimov",
            email: "d.karimov@example.uz",
            phone: "+998 90 111 22 33",
            role: "OWNER",
            status: "ACTIVE",
            totpEnabled: true,
            me: true,
            activeSessions: 1,
          },
        ],
        invites: [],
      },
    }),
    useResendInvite: () => idle,
    useRevokeInvite: () => idle,
  };
});

describe("SA-KARKAS 3: xodimlar jadvali", () => {
  it("dizayndagi ustunlar: Email va Telefon alohida, rol — belgi", () => {
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { enabled: false } } })}>
        <StaffScreen />
      </QueryClientProvider>,
    );
    expect(screen.getByRole("columnheader", { name: "E-pochta" })).toBeInTheDocument();
    expect(screen.getByRole("columnheader", { name: "Telefon" })).toBeInTheDocument();
    expect(screen.getByText("d.karimov@example.uz")).toBeInTheDocument();
    expect(screen.getByText("+998 90 111 22 33")).toBeInTheDocument();
    expect(screen.getByText("Egasi")).toBeInTheDocument();
  });

  it("oʻz qatorida «Siz» (ism ostida)", () => {
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { enabled: false } } })}>
        <StaffScreen />
      </QueryClientProvider>,
    );
    expect(screen.getByText("Siz")).toBeInTheDocument();
    expect(screen.getByTitle("Dilshod Karimov")).toBeInTheDocument();
  });
});
