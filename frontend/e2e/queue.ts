import { expect, request } from "@playwright/test";

/**
 * NQ (qatʼiy navbat): yigʻuvchi buyurtma tanlamaydi. Aniq buyurtmani yigʻish kerak boʻlgan e2e larda Ombor mudiri (keeper.1)
 * uni picker.1 ga «Navbatsiz berish» qiladi (API orqali) — picker.1 «Keyingisini olish»ni bosganda shu buyurtma birinchi chiqadi.
 */
export async function assignToPicker(number: string, picker = "Yusuf Yigʻuvchiyev"): Promise<void> {
  const ctx = await request.newContext({ baseURL: process.env.E2E_BASE_URL ?? "http://localhost:3000" });
  try {
    await ctx.get("/api/auth/csrf");
    const xsrf = async () => decodeURIComponent((await ctx.storageState()).cookies.find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
    const login = await ctx.post("/api/auth/login", {
      headers: { "X-XSRF-TOKEN": await xsrf() },
      data: { login: "keeper.1", password: "Rol-parol-2026" },
    });
    expect(login.ok(), "keeper.1 kirishi").toBeTruthy();
    await ctx.get("/api/auth/csrf");
    const page = (await (await ctx.get(`/api/orders?q=${encodeURIComponent(number)}`)).json()) as {
      items: { id: number; number: string; branchId: number }[];
    };
    const order = page.items.find((o) => o.number === number);
    expect(order, `buyurtma ${number}`).toBeTruthy();
    const pickers = (await (await ctx.get(`/api/orders/pickers?branchId=${order!.branchId}`)).json()) as { id: number; name: string }[];
    const p = pickers.find((x) => x.name === picker);
    expect(p, `yigʻuvchi ${picker}`).toBeTruthy();
    const res = await ctx.post(`/api/orders/${order!.id}/assign-picker`, {
      headers: { "X-XSRF-TOKEN": await xsrf() },
      data: { pickerId: p!.id, reason: "E2E: aniq buyurtma" },
    });
    expect(res.status(), await res.text()).toBe(200);
  } finally {
    await ctx.dispose();
  }
}
