import { act, renderHook } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ApiError } from "./api/errors";
import { createOrUpdateDraft, newClientRequestId, useClientRequestId } from "./client-request";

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

describe("createOrUpdateDraft — avtomatik saqlanadigan qoralama", () => {
  const changed = new ApiError(409, { code: "request.changed", ref: { type: "zone_transfer", id: 7 } });

  it("birinchi urinish boshqa maʼlumot bilan saqlangan — ikkinchi qoralama emas, oʻsha yangilanadi", async () => {
    const update = vi.fn(async (id: number) => `put ${id}`);
    await expect(createOrUpdateDraft(() => Promise.reject(changed), update)).resolves.toBe("put 7");
    expect(update).toHaveBeenCalledTimes(1);
  });

  it("muvaffaqiyat va boshqa xatolarda yangilash chaqirilmaydi", async () => {
    const update = vi.fn(async () => "put");
    await expect(createOrUpdateDraft(async () => "post", update)).resolves.toBe("post");
    const other = new ApiError(409, { code: "transfer.zk.notEnough" });
    await expect(createOrUpdateDraft(() => Promise.reject(other), update)).rejects.toBe(other);
    expect(update).not.toHaveBeenCalled();
  });
});
