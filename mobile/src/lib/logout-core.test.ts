import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { runLogout, type LogoutSteps } from "./logout-core.ts";

function steps(failRevoke = false): LogoutSteps & { calls: string[] } {
  const calls: string[] = [];
  const step = (name: string) => async () => {
    calls.push(name);
  };
  return {
    calls,
    unregisterPush: step("push"),
    revoke: async () => {
      calls.push("revoke");
      if (failRevoke) throw new Error("tarmoq yoʻq");
    },
    clearSession: step("session"),
    clearPin: step("pin"),
    wipeLocal: step("wipe"),
  };
}

describe("chiqish: navbat faqat aniq chiqishda oʻchadi", () => {
  it("PIN bloklandi / «PIN-ni unutdim» (wipe yoʻq) — sessiya tozalanadi, navbat saqlanadi", async () => {
    const s = steps();
    await runLogout(s);
    assert.deepEqual(s.calls, ["push", "revoke", "session", "pin"]);
  });

  it("wipe: false — navbat saqlanadi", async () => {
    const s = steps();
    await runLogout(s, { wipe: false });
    assert.ok(!s.calls.includes("wipe"));
  });

  it("«Chiqish» tasdiq bilan (wipe: true) — navbat oʻchiriladi, sessiyadan keyin", async () => {
    const s = steps();
    await runLogout(s, { wipe: true });
    assert.deepEqual(s.calls, ["push", "revoke", "session", "pin", "wipe"]);
  });

  it("server javob bermasa ham mahalliy sessiya tozalanadi", async () => {
    const s = steps(true);
    await runLogout(s);
    assert.deepEqual(s.calls, ["push", "revoke", "session", "pin"]);
  });
});
