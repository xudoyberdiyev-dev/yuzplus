import { act, renderHook } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ApiError } from "./api/errors";
import { closedDraft, createOrUpdateDraft, newClientRequestId, updateOwnDraft, useClientRequestId, useOwnDraft } from "./client-request";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

describe("clientRequestId — takroriy yuborishdan himoya kaliti", () => {
  it("UUID v4; har chaqiruvda yangi", () => {
    const a = newClientRequestId();
    expect(a).toMatch(UUID);
    expect(newClientRequestId()).not.toBe(a);
  });

  it("crypto.randomUUID yoʻq (http) — getRandomValues dan v4", () => {
    const c = globalThis.crypto as { randomUUID?: unknown };
    const original = c.randomUUID;
    Object.defineProperty(c, "randomUUID", { value: undefined, configurable: true, writable: true });
    try {
      expect(newClientRequestId()).toMatch(UUID);
    } finally {
      Object.defineProperty(c, "randomUUID", { value: original, configurable: true, writable: true });
    }
  });

  it("forma davomida (qayta chizish, qayta urinish) kalit oʻzgarmaydi; renew — yangisi", () => {
    const { result, rerender } = renderHook(() => useClientRequestId());
    const first = result.current.key;
    expect(first).toMatch(UUID);
    rerender();
    rerender();
    expect(result.current.key, "qayta chizishda — oʻsha kalit").toBe(first);
    act(() => result.current.renew());
    expect(result.current.key).not.toBe(first);
    expect(result.current.key).toMatch(UUID);
  });

  it("har forma (komponent) — oʻz kaliti", () => {
    const a = renderHook(() => useClientRequestId());
    const b = renderHook(() => useClientRequestId());
    expect(a.result.current.key).not.toBe(b.result.current.key);
  });
});

describe("updateOwnDraft — ochilgan qoralamani saqlash", () => {
  it("useOwnDraft: versiya faqat ochilishda oʻqiladi", () => {
    const { result, rerender } = renderHook(({ v }) => useOwnDraft(v), { initialProps: { v: 4 } });
    rerender({ v: 9 });
    expect(result.current.current.version).toBe(4);
  });

  it("har saqlash — oxirgi javobdagi versiya bilan; xatoda versiya oʻzgarmaydi", async () => {
    const own = { version: 4 };
    const update = vi.fn(async (expected: number) => ({ version: expected + 1 }));
    await updateOwnDraft(own, update);
    await expect(updateOwnDraft(own, () => Promise.reject(new TypeError("Failed to fetch")))).rejects.toThrow();
    await updateOwnDraft(own, update);
    expect(update.mock.calls).toEqual([[4], [5]]);
    expect(own.version).toBe(6);
  });
});

describe("createOrUpdateDraft — avtomatik saqlanadigan qoralama", () => {
  const changed = new ApiError(409, { code: "request.changed", ref: { type: "zone_transfer", id: 7 } });
  const lost = () => Promise.reject(changed);

  it("javobi yoʻqolgan qoralama yangilanadi: avval boshlangʻich versiya (0), keyin oʻz javobidagisi", async () => {
    const own = { version: 0 };
    const update = vi.fn(async (_id: number, expected: number) => ({ version: expected + 1 }));
    await createOrUpdateDraft(own, lost, update);
    await createOrUpdateDraft(own, lost, update);
    expect(update.mock.calls).toEqual([
      [7, 0],
      [7, 1],
    ]);
    expect(own.version).toBe(2);
  });

  it("boshqa xodim oʻzgartirgan — 409 yuqoriga chiqadi, versiya oʻzgarmaydi, qayta yozilmaydi", async () => {
    const own = { version: 0 };
    const elsewhere = new ApiError(409, { code: "draft.changedElsewhere", detail: "Boshqa joyda", ref: { type: "zone_transfer", id: 7 } });
    const update = vi.fn(() => Promise.reject(elsewhere));
    await expect(createOrUpdateDraft(own, lost, update)).rejects.toBe(elsewhere);
    expect(update).toHaveBeenCalledTimes(1);
    expect(own.version).toBe(0);
    expect(closedDraft(elsewhere)).toEqual({ id: 7, message: "Boshqa joyda" });
  });

  it("muvaffaqiyat va boshqa xatolarda yangilash chaqirilmaydi; qoldiq yoki tarmoq xatosi avtosaqlashni toʻxtatmaydi", async () => {
    const update = vi.fn(async () => ({ version: 9 }));
    const own = { version: 0 };
    await expect(createOrUpdateDraft(own, async () => ({ version: 3 }), update)).resolves.toEqual({ version: 3 });
    expect(own.version).toBe(3);
    const other = new ApiError(409, { code: "transfer.zk.notEnough" });
    await expect(createOrUpdateDraft(own, () => Promise.reject(other), update)).rejects.toBe(other);
    expect(update).not.toHaveBeenCalled();
    expect(closedDraft(other)).toBeNull();
    expect(closedDraft(new TypeError("Failed to fetch"))).toBeNull();
  });

  it.each(["transfer.zk.notDraft", "transfer.ok.badStatus"])("%s — hujjat endi qoralama emas, avtosaqlash toʻxtaydi", (code) => {
    expect(closedDraft(new ApiError(409, { code, ref: { type: "zone_transfer", id: 4 } }))?.id).toBe(4);
  });
});
