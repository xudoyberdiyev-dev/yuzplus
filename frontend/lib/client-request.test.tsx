import { act, renderHook } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ApiError } from "./api/errors";
import {
  autosaveDelay,
  closedDraft,
  createOrUpdateDraft,
  newClientRequestId,
  stopOrFail,
  updateOwnDraft,
  useClientRequestId,
  useOwnDraft,
} from "./client-request";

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

  it("har saqlash — oxirgi javobdagi versiya bilan", async () => {
    const own = { version: 4 };
    const update = vi.fn(async (expected: number) => ({ version: expected + 1 }));
    await updateOwnDraft(own, update);
    await updateOwnDraft(own, update);
    expect(update.mock.calls).toEqual([[4], [5]]);
    expect(own.version).toBe(6);
  });

  /** Server: versiya mos — yozadi; mos emas, mazmun bir xil — hozirgisi; aks holda 409. */
  const server = () => {
    const db = { version: 4, body: "a" };
    const put =
      (body: string, lose = false) =>
      async (expected: number) => {
        if (expected === db.version) Object.assign(db, { version: db.version + 1, body });
        else if (db.body !== body) throw new ApiError(409, { code: "draft.changedElsewhere", ref: { type: "zone_transfer", id: 7 } });
        if (lose) throw new TypeError("Failed to fetch");
        return { version: db.version };
      };
    return { db, put };
  };

  it("javob yoʻqoldi, xodim yana oʻzgartirdi — yolgʻon 409 yoʻq, oxirgi mazmun saqlanadi", async () => {
    const { db, put } = server();
    const own = { version: 4 };
    let lose = true;
    const first = (v: number) => put("b", lose)(v);
    await expect(updateOwnDraft(own, first)).rejects.toThrow("Failed to fetch");
    lose = false;
    await updateOwnDraft(own, put("c"));
    expect(db).toEqual({ version: 6, body: "c" });
    await updateOwnDraft(own, put("d"));
    expect(db).toEqual({ version: 7, body: "d" });
  });

  it("javob yoʻqoldi va hamkasb oʻzgartirdi — 409, hamkasbniki joyida", async () => {
    const { db, put } = server();
    const own = { version: 4 };
    await expect(updateOwnDraft(own, put("b", true))).rejects.toThrow("Failed to fetch");
    Object.assign(db, { version: 6, body: "hamkasb" });
    await expect(updateOwnDraft(own, put("c"))).rejects.toMatchObject({ code: "draft.changedElsewhere" });
    expect(db.body).toBe("hamkasb");
  });

  it.each([401, 403, 429])("qayta yuborish %i bilan qaytdi — natija hali nomaʼlum, keyingi safar yana oʻsha mazmun", async (status) => {
    const own: { version: number; unsure?: (v: number) => Promise<{ version: number }> } = { version: 4 };
    const old = vi
      .fn()
      .mockRejectedValueOnce(new TypeError("Failed to fetch"))
      .mockRejectedValueOnce(new ApiError(status, undefined))
      .mockResolvedValueOnce({ version: 5 });
    const next = vi.fn(async (v: number) => ({ version: v + 1 }));
    await expect(updateOwnDraft(own, old)).rejects.toThrow("Failed to fetch");
    await expect(updateOwnDraft(own, next)).rejects.toMatchObject({ status });
    expect(next, "yangi mazmun eski versiya ustiga ketmaydi").not.toHaveBeenCalled();
    expect(own.unsure).toBe(old);
    await expect(updateOwnDraft(own, next)).resolves.toEqual({ version: 6 });
    expect(old.mock.calls).toEqual([[4], [4], [4]]);
    expect(next.mock.calls).toEqual([[5]]);
    expect(own.unsure).toBeUndefined();
  });

  it("nomaʼlum mazmun keyin rad etilsa (qoldiq yetmaydi) — yangisi baribir yuboriladi", async () => {
    const own = { version: 4 };
    const old = vi
      .fn()
      .mockRejectedValueOnce(new ApiError(503, undefined))
      .mockRejectedValueOnce(new ApiError(409, { code: "stock.insufficient" }));
    await expect(updateOwnDraft(own, old)).rejects.toThrow();
    await expect(updateOwnDraft(own, async (v) => ({ version: v + 1 }))).resolves.toEqual({ version: 5 });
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

  it.each(["transfer.zk.notDraft", "transfer.ok.badStatus", "draft.changedBeforeSend"])(
    "%s — hujjat endi qoralama emas, avtosaqlash toʻxtaydi",
    (code) => {
      expect(closedDraft(new ApiError(409, { code, ref: { type: "zone_transfer", id: 4 } }))?.id).toBe(4);
    },
  );
});

describe("stopOrFail — joʻnatish xatosi: toʻxtatish yoki toast", () => {
  it("hujjat boshqa joyda oʻzgargan (409) — faqat toʻxtatish, toast yoʻq (matn bir marta — ogohlantirishda)", () => {
    const stop = vi.fn();
    const fail = vi.fn();
    stopOrFail(
      new ApiError(409, { code: "draft.changedBeforeSend", detail: "Hamkasb oʻzgartirdi", ref: { type: "warehouse_transfer", id: 7 } }),
      stop,
      fail,
    );
    expect(stop).toHaveBeenCalledWith({ id: 7, message: "Hamkasb oʻzgartirdi" });
    expect(fail).not.toHaveBeenCalled();
  });

  it("boshqa xato (qoldiq yetmaydi, tarmoq) — toast, toʻxtatilmaydi", () => {
    const stop = vi.fn();
    const fail = vi.fn();
    const other = new ApiError(409, { code: "transfer.zk.notEnough" });
    const net = new TypeError("Failed to fetch");
    stopOrFail(other, stop, fail);
    stopOrFail(net, stop, fail);
    expect(stop).not.toHaveBeenCalled();
    expect(fail.mock.calls).toEqual([[other], [net]]);
  });
});

describe("autosaveDelay — avtosaqlash xatosidan keyingi oraliq", () => {
  it("0,8 → 1,6 → 3,2 … 30 s dan oshmaydi", () => {
    expect([0, 1, 2, 3, 4, 5, 6, 10, 50].map(autosaveDelay)).toEqual([800, 1600, 3200, 6400, 12_800, 25_600, 30_000, 30_000, 30_000]);
  });
});
