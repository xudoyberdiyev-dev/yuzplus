import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { drain, OwnedList, orphanCount, SessionGoneError, type LocalIo } from "./owned-list.ts";
import { FORMAT_MARKER, ORPHANS_FILE } from "./owner-core.ts";

type Item = { id: string; kind: string; employeeId?: number };

function memoryIo(files: Record<string, unknown> = {}): LocalIo & { files: Record<string, unknown> } {
  return {
    files,
    async read<T>(name: string, fallback: T): Promise<T> {
      return name in files ? (structuredClone(files[name]) as T) : fallback;
    },
    async write(name: string, value: unknown): Promise<void> {
      files[name] = structuredClone(value);
    },
  };
}

/** Telefon: SecureStore'dagi joriy xodim (null — sessiya yoʻq). */
function phone(io: LocalIo, file = "oflayn-navbat.json") {
  const state = { me: null as number | null };
  const me = async () => state.me;
  const list = new OwnedList<Item>(io, file, me);
  const sent: { id: string; as: number | null }[] = [];
  const flush = () =>
    drain(list, me, (x) => x.id, async (x) => {
      sent.push({ id: x.id, as: state.me });
      return "done";
    });
  return { state, list, sent, flush, me };
}

describe("eski format: bir martalik koʻchirish (belgi fayli bilan)", () => {
  it("sessiya bor — egasiz yozuvlar joriy xodimniki boʻladi va yuboriladi", async () => {
    const io = memoryIo({ "oflayn-navbat.json": [{ id: "1", kind: "deliver" }] });
    const p = phone(io);
    p.state.me = 7;
    assert.deepEqual(await p.list.load(), [{ id: "1", kind: "deliver", employeeId: 7 }]);
    assert.deepEqual(io.files["oflayn-navbat.json"], [{ id: "1", kind: "deliver", employeeId: 7 }]);
    assert.deepEqual(io.files[FORMAT_MARKER], { "oflayn-navbat.json": 1 });
    await p.flush();
    assert.deepEqual(p.sent, [{ id: "1", as: 7 }]);
  });

  it("sessiya yoʻq — oʻchirilmaydi, yuborilmaydi, alohida saqlanib sanaladi; keyin kirgan B nomidan ham yuborilmaydi", async () => {
    const io = memoryIo({ "oflayn-navbat.json": [{ id: "1", kind: "deliver" }] });
    const p = phone(io);
    assert.deepEqual(await p.list.load(), []);
    assert.deepEqual(io.files[ORPHANS_FILE], { "oflayn-navbat.json": [{ id: "1", kind: "deliver" }] });
    assert.equal(await orphanCount(io), 1);
    p.state.me = 8;
    p.list.reset();
    assert.deepEqual(await p.list.load(), []);
    await p.flush();
    assert.deepEqual(p.sent, []);
    assert.equal(await orphanCount(io), 1, "egasiz yozuv chiqishgacha saqlanadi");
  });

  it("koʻchirish bir marta: belgi bor boʻlsa keyingi egasiz yozuv xodimga bogʻlanmaydi", async () => {
    const io = memoryIo({ "oflayn-navbat.json": [{ id: "9", kind: "x" }], [FORMAT_MARKER]: { "oflayn-navbat.json": 1 } });
    const p = phone(io);
    p.state.me = 7;
    assert.deepEqual(await p.list.load(), []);
    assert.equal(await p.list.countAll(), 1, "oʻchirilmaydi, faqat yashiriladi");
  });

  it("xatolar roʻyxati: begona/eski yozuv save() da ustidan yozilmaydi", async () => {
    const io = memoryIo({ "oflayn-xatolar.json": [{ id: "a", kind: "deliver", employeeId: 5 }] });
    const p = phone(io, "oflayn-xatolar.json");
    p.state.me = 7;
    await p.list.load();
    p.list.replace(() => []); // «Yopish» — faqat oʻziniki
    await p.list.save();
    assert.deepEqual(io.files["oflayn-xatolar.json"], [{ id: "a", kind: "deliver", employeeId: 5 }]);
  });
});

describe("A navbatga qoʻydi → 401 → B kirdi → A qaytdi", () => {
  it("A yozuvi saqlanadi va faqat A sessiyasida yuboriladi; B nomidan hech qachon", async () => {
    const io = memoryIo({ [FORMAT_MARKER]: { "oflayn-navbat.json": 1 } });
    const p = phone(io);
    p.state.me = 1; // A
    await p.list.add({ id: "a1", kind: "deliver" });

    p.state.me = null; // 401: clearSession — me oʻchdi
    await p.flush();
    assert.deepEqual(p.sent, [], "sessiyasiz yuborilmaydi");

    p.state.me = 2; // B kirdi (startSession → reloadQueue)
    p.list.reset();
    assert.deepEqual(await p.list.load(), [], "B A ning yozuvini koʻrmaydi");
    await p.list.add({ id: "b1", kind: "point" });
    await p.flush();
    assert.deepEqual(p.sent, [{ id: "b1", as: 2 }]);
    assert.deepEqual(io.files["oflayn-navbat.json"], [{ id: "a1", kind: "deliver", employeeId: 1 }], "A yozuvi faylda qoldi");
    assert.equal(await p.list.countAll(), 1, "chiqish ogohlantirishida sanaladi");

    p.state.me = 1; // A qaytdi
    p.list.reset();
    await p.flush();
    assert.deepEqual(p.sent, [{ id: "b1", as: 2 }, { id: "a1", as: 1 }]);
    assert.deepEqual(io.files["oflayn-navbat.json"], []);
  });

  it("sessiya reload'siz almashsa ham (B kirdi, navbat hali A uchun yuklangan) — A yozuvi B nomidan yuborilmaydi", async () => {
    const io = memoryIo({ [FORMAT_MARKER]: { "oflayn-navbat.json": 1 } });
    const p = phone(io);
    p.state.me = 1;
    await p.list.add({ id: "a1", kind: "deliver" });
    p.state.me = 2;
    await p.flush();
    assert.deepEqual(p.sent, []);
    assert.deepEqual(io.files["oflayn-navbat.json"], [{ id: "a1", kind: "deliver", employeeId: 1 }]);
  });
});

describe("yuborish paytida tozalash/qayta oʻqish", () => {
  it("flush await paytida wipe boʻlsa — eski navbat qayta yozilmaydi", async () => {
    const io = memoryIo({ [FORMAT_MARKER]: { "oflayn-navbat.json": 1 } });
    const p = phone(io);
    p.state.me = 1;
    await p.list.add({ id: "a1", kind: "deliver" });
    await p.list.add({ id: "a2", kind: "deliver" });
    let calls = 0;
    await drain(p.list, p.me, (x) => x.id, async () => {
      calls++;
      await p.list.wipe(); // chiqish (tasdiq bilan) yuborish paytida
      return "done";
    });
    assert.equal(calls, 1);
    assert.deepEqual(io.files["oflayn-navbat.json"], []);
  });

  it("flush await paytida reload boʻlsa — yozmasdan chiqadi (fayldagi holat buzilmaydi)", async () => {
    const io = memoryIo({ [FORMAT_MARKER]: { "oflayn-navbat.json": 1 } });
    const p = phone(io);
    p.state.me = 1;
    await p.list.add({ id: "a1", kind: "deliver" });
    const gen = p.list.generation;
    await drain(p.list, p.me, (x) => x.id, async (_x, alive) => {
      p.list.reset(); // kirish → reloadQueue
      assert.equal(alive(), false);
      return "done";
    });
    assert.notEqual(p.list.generation, gen);
    assert.deepEqual(io.files["oflayn-navbat.json"], [{ id: "a1", kind: "deliver", employeeId: 1 }]);
  });

  it("load paytida reset — eski oʻqish natijasi xotiraga tushmaydi", async () => {
    const io = memoryIo({ [FORMAT_MARKER]: { "oflayn-navbat.json": 1 }, "oflayn-navbat.json": [{ id: "a1", kind: "x", employeeId: 1 }] });
    const p = phone(io);
    p.state.me = 1;
    const first = p.list.load();
    p.state.me = 2;
    p.list.reset();
    assert.deepEqual(await first, []);
    assert.equal(p.list.loadedFor, 2);
  });
});

describe("sessiyasiz navbatga qoʻyish", () => {
  it("SessionGoneError — jim yoʻqolmaydi", async () => {
    const p = phone(memoryIo());
    await assert.rejects(p.list.add({ id: "x", kind: "deliver" }), SessionGoneError);
  });
});
