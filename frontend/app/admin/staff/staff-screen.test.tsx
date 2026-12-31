import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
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
            resetLocked: true,
          },
          {
            accountId: 2,
            login: "aziz",
            fullName: "Aziz Egasi",
            role: "OWNER",
            status: "ACTIVE",
            totpEnabled: true,
            me: false,
            activeSessions: 0,
            resetLocked: true,
          },
          {
            accountId: 4,
            login: "sobiq",
            fullName: "Sobiq Egasi",
            role: "SUPPORT",
            status: "ACTIVE",
            totpEnabled: true,
            me: false,
            activeSessions: 0,
            resetLocked: true,
          },
          {
            accountId: 3,
            login: "madina",
            fullName: "Madina Yordam",
            role: "SUPPORT",
            status: "ACTIVE",
            totpEnabled: true,
            me: false,
            activeSessions: 0,
            resetLocked: false,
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
    expect(screen.getAllByText("Egasi").length).toBeGreaterThan(0);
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

  it("Egasi va sobiq Egasida (server «resetLocked») 2FA va parolni tiklash yoʻq; boshqa xodimda — bor", async () => {
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { enabled: false } } })}>
        <StaffScreen />
      </QueryClientProvider>,
    );
    const menuOf = async (name: string) => {
      const row = screen.getByTitle(name).closest("tr") as HTMLElement;
      await userEvent.click(within(row).getByRole("button", { name: "Amallar" }));
      return screen.getByRole("menu");
    };
    let menu = await menuOf("Aziz Egasi");
    expect(within(menu).queryByRole("menuitem", { name: "2FA’ni qayta oʻrnatish" })).not.toBeInTheDocument();
    expect(within(menu).queryByRole("menuitem", { name: "Parolni tiklash havolasi" })).not.toBeInTheDocument();
    expect(within(menu).getByRole("menuitem", { name: "Bloklash" })).toBeInTheDocument();
    await userEvent.keyboard("{Escape}");
    menu = await menuOf("Sobiq Egasi");
    expect(within(menu).queryByRole("menuitem", { name: "2FA’ni qayta oʻrnatish" })).not.toBeInTheDocument();
    expect(within(menu).queryByRole("menuitem", { name: "Parolni tiklash havolasi" })).not.toBeInTheDocument();
    await userEvent.keyboard("{Escape}");
    menu = await menuOf("Madina Yordam");
    expect(within(menu).getByRole("menuitem", { name: "2FA’ni qayta oʻrnatish" })).toBeInTheDocument();
    expect(within(menu).getByRole("menuitem", { name: "Parolni tiklash havolasi" })).toBeInTheDocument();
  });

  it("tiklash yopiq qatorda (oʻzi emas) qisqa izoh bor; boshqa xodimda va oʻz qatorida — yoʻq", () => {
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { enabled: false } } })}>
        <StaffScreen />
      </QueryClientProvider>,
    );
    const rowOf = (name: string) => screen.getByTitle(name).closest("tr") as HTMLElement;
    const note = "Tiklash faqat texnik yordam orqali";
    expect(within(rowOf("Aziz Egasi")).getByText(note)).toBeInTheDocument();
    expect(within(rowOf("Sobiq Egasi")).getByText(note)).toBeInTheDocument();
    expect(within(rowOf("Madina Yordam")).queryByText(note)).not.toBeInTheDocument();
    expect(within(rowOf("Dilshod Karimov")).queryByText(note)).not.toBeInTheDocument();
  });
});
