import { afterEach, describe, expect, it, vi } from "vitest";
import { fromShell, resetShell, setShellLoaderForTests, SHELL_WINDOW_MS, type Shell } from "./shell";

const SHELL = {
  me: {
    id: 1,
    login: "d",
    fullName: "D",
    role: { code: "DIRECTOR", name: "Direktor", home: "director" },
    branchId: null,
    mustChangePassword: false,
    allBranches: true,
    permissions: [],
  },
  profile: { id: 1 },
  branches: [{ id: 7, code: "TSH", name: "Toshkent" }],
  badges: { orders: null, shipments: null, expiry: null, company: "100+", logoVersion: null },
  unread: null,
  notifications: { items: [], unread: 2 },
} as unknown as Shell;

afterEach(() => setShellLoaderForTests(null));

describe("fromShell (TZ5-1)", () => {
  it("bitta qobiq soʻrovi barcha qismlarga yetadi; har qism bir marta, keyingisi oʻz endpointi", async () => {
    const loader = vi.fn(async () => SHELL);
    setShellLoaderForTests(loader);
    const own = vi.fn(async () => "own" as never);
    const [me, branches, notifications] = await Promise.all([
      fromShell("me", own),
      fromShell("branches", own),
      fromShell("notifications", own),
    ]);
    expect(loader).toHaveBeenCalledTimes(1);
    expect(own).not.toHaveBeenCalled();
    expect(me).toBe(SHELL.me);
    expect(branches).toBe(SHELL.branches);
    expect(notifications).toBe(SHELL.notifications);
    // Ikkinchi marta (polling / invalidatsiya) — oʻz endpointi
    expect(await fromShell("me", own)).toBe("own");
    expect(loader).toHaveBeenCalledTimes(1);
  });

  it("null qism (ruxsat yoʻq) va qobiq xatosi — oʻz endpointi (avvalgi xatti-harakat)", async () => {
    setShellLoaderForTests(async () => SHELL);
    const own = vi.fn(async () => ({ messages: 0, openTasks: 0 }));
    expect(await fromShell("unread", own)).toEqual({ messages: 0, openTasks: 0 });
    expect(own).toHaveBeenCalledTimes(1);

    setShellLoaderForTests(async () => {
      throw new Error("401");
    });
    const ownMe = vi.fn(async () => SHELL.me);
    expect(await fromShell("me", ownMe)).toBe(SHELL.me);
    expect(ownMe).toHaveBeenCalledTimes(1);
  });

  it("sahifa ochilgandan keyin (oyna oʻtgach) qobiq ishlatilmaydi; resetShell — yangi qobiq", async () => {
    const loader = vi.fn(async () => SHELL);
    setShellLoaderForTests(loader);
    let t = 1_000;
    const now = () => t;
    const own = vi.fn(async () => [] as never);
    await fromShell("me", own, now);
    t += SHELL_WINDOW_MS + 1;
    await fromShell("profile", own, now);
    expect(own).toHaveBeenCalledTimes(1);
    expect(loader).toHaveBeenCalledTimes(1);
    resetShell();
    expect(await fromShell("profile", own, now)).toBe(SHELL.profile);
    expect(loader).toHaveBeenCalledTimes(2);
  });
});
