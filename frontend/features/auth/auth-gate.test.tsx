import { QueryClientProvider, useQuery } from "@tanstack/react-query";
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api/errors";
import { MAINTENANCE_KEY, makeQueryClient } from "@/lib/api/query-client";
import { renderIntl as render } from "@/test/render";
import { AuthGate } from "./auth-gate";

const refetch = vi.fn();

vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn() }), usePathname: () => "/orders" }));
vi.mock("./session", () => ({
  useMe: () => ({ data: { mustChangePassword: false, permissions: [], fullName: "Sinov" }, error: null, refetch }),
}));

const info = { message: "Baza yangilanadi", startsAt: "2026-11-28T21:00:00Z", endsAt: "2026-11-28T23:00:00Z" };
let fail = true;

/** Kirib turgan foydalanuvchining istalgan sahifa soʻrovi rejim boshlangach 503 oladi. */
function Page() {
  useQuery({
    queryKey: ["orders"],
    queryFn: async () => {
      if (fail) throw new ApiError(503, { code: "maintenance.active", detail: "Texnik ishlar", maintenance: info });
      return [];
    },
  });
  return <p>Buyurtmalar</p>;
}

describe("SA6-5: AuthGate — texnik ishlar", () => {
  it("keshda `me` boʻlsa ham har qanday soʻrovning 503 xatosi J sahifasini chiqaradi; «Qayta urinish» holatni tozalaydi", async () => {
    const qc = makeQueryClient();
    render(
      <QueryClientProvider client={qc}>
        <AuthGate>
          <Page />
        </AuthGate>
      </QueryClientProvider>,
    );
    await waitFor(() => expect(screen.getByTestId("maintenance-notice")).toBeInTheDocument());
    expect(screen.getByText("Baza yangilanadi")).toBeInTheDocument();
    expect(screen.queryByText("Buyurtmalar")).not.toBeInTheDocument();

    fail = false;
    fireEvent.click(screen.getByRole("button"));
    await waitFor(() => expect(screen.getByText("Buyurtmalar")).toBeInTheDocument());
    expect(refetch).toHaveBeenCalled();
  });

  it("kirishda 503 (texnik ishlar), keyin muvaffaqiyatli kirish — J sahifasi qolib ketmaydi", async () => {
    const qc = makeQueryClient();
    let loginFails = true;
    const login = () =>
      qc
        .getMutationCache()
        .build(qc, {
          mutationFn: async () => {
            if (loginFails) throw new ApiError(503, { code: "maintenance.active", detail: "Texnik ishlar", maintenance: info });
            return { mustChangePassword: false };
          },
        })
        .execute(undefined);
    await expect(login()).rejects.toBeInstanceOf(ApiError);
    expect(qc.getQueryData(MAINTENANCE_KEY)).toEqual(info);

    loginFails = false;
    fail = false;
    await login();
    expect(qc.getQueryData(MAINTENANCE_KEY)).toBeNull();

    render(
      <QueryClientProvider client={qc}>
        <AuthGate>
          <Page />
        </AuthGate>
      </QueryClientProvider>,
    );
    await waitFor(() => expect(screen.getByText("Buyurtmalar")).toBeInTheDocument());
    expect(screen.queryByTestId("maintenance-notice")).not.toBeInTheDocument();
  });

  it("istalgan muvaffaqiyatli soʻrov eski texnik ishlar holatini tozalaydi", async () => {
    const qc = makeQueryClient();
    qc.setQueryData(MAINTENANCE_KEY, info);
    await qc.fetchQuery({ queryKey: ["ok"], queryFn: async () => 1 });
    expect(qc.getQueryData(MAINTENANCE_KEY)).toBeNull();
  });
});
