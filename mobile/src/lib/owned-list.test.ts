import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { claimOrphans, discardOrphans, drain, OwnedList, orphanCount, orphanTarget, serial, SessionGoneError, type LocalIo } from "./owned-list.ts";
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

  it("yuborilgandan keyin reload boʻlsa ham yozuv id boʻyicha fayldan chiqadi — qayta yuborilmaydi", async () => {
    const io = memoryIo({ [FORMAT_MARKER]: { "oflayn-navbat.json": 1 } });
    const p = phone(io);
    p.state.me = 1;
    await p.list.add({ id: "a1", kind: "deliver" });
    await p.list.add({ id: "a2", kind: "deliver" });
    const gen = p.list.generation;
    const sent: string[] = [];
    await drain(p.list, p.me, (x) => x.id, async (x, alive) => {
      sent.push(x.id);
      if (x.id === "a1") {
        p.list.reset(); // kirish → reloadQueue (yuborish paytida)
        assert.equal(alive(), false);
      }
      return "done";
    });
    assert.notEqual(p.list.generation, gen);
    assert.deepEqual(sent, ["a1"], "eski holat bilan keyingisiga oʻtilmaydi");
    assert.deepEqual(io.files["oflayn-navbat.json"], [{ id: "a2", kind: "deliver", employeeId: 1 }]);
    await p.flush();
    assert.deepEqual(p.sent, [{ id: "a2", as: 1 }], "a1 ikkinchi marta yuborilmaydi");
  });

  it("yuborish paytida navbat boshqa xodim uchun qayta yuklansa ham yuborilgan yozuv chiqadi, begonasi qoladi", async () => {
    const io = memoryIo({
      [FORMAT_MARKER]: { "oflayn-navbat.json": 1 },
      "oflayn-navbat.json": [
        { id: "a1", kind: "deliver", employeeId: 1 },
        { id: "b1", kind: "deliver", employeeId: 2 },
      ],
    });
    const p = phone(io);
    p.state.me = 1;
    await drain(p.list, p.me, (x) => x.id, async () => {
      p.state.me = 2;
      p.list.reset();
      await p.list.load(); // B uchun yuklandi: a1 endi «begona»
      return "done";
    });
    assert.deepEqual(io.files["oflayn-navbat.json"], [{ id: "b1", kind: "deliver", employeeId: 2 }]);
    assert.deepEqual(p.list.current(), [{ id: "b1", kind: "deliver", employeeId: 2 }]);
  });

  it("rewrite: yuklanmagan navbatda fayl toʻgʻridan-toʻgʻri oʻzgaradi, keyingi load yangisini oʻqiydi", async () => {
    const io = memoryIo({ [FORMAT_MARKER]: { "oflayn-navbat.json": 1 }, "oflayn-navbat.json": [{ id: "a1", kind: "x", employeeId: 1 }] });
    const p = phone(io);
    p.state.me = 1;
    const pendingLoad = p.list.load();
    await p.list.rewrite((xs) => xs.map((x) => ({ ...x, kind: "y" })));
    await pendingLoad;
    assert.deepEqual(await p.list.load(), [{ id: "a1", kind: "y", employeeId: 1 }]);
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

/** Har oʻqish/yozish alohida makrotopshiriq — ikki navbat oraligʻida aralashib ketishi mumkin. */
function slowIo(files: Record<string, unknown> = {}): LocalIo & { files: Record<string, unknown> } {
  const io = memoryIo(files);
  const tick = () => new Promise((r) => setTimeout(r, 1));
  return {
    files,
    async read<T>(name: string, fallback: T): Promise<T> {
      const v = await io.read(name, fallback);
      await tick();
      return v;
    },
    async write(name: string, value: unknown): Promise<void> {
      await tick();
      await io.write(name, value);
    },
  };
}

describe("sessiyasiz bir vaqtda ikki navbat koʻchirilsa", () => {
  it("egasizlar fayli va koʻchirish belgisi ustma-ust yozilmaydi (bitta yozuvchi)", async () => {
    const io = slowIo({
      "oflayn-navbat.json": [{ id: "q1", kind: "deliver" }],
      "chat-navbat.json": [{ id: "c1", kind: "msg" }],
      "oflayn-xatolar.json": [{ id: "f1", kind: "deliver" }],
    });
    const me = async () => null;
    const lists = ["oflayn-navbat.json", "chat-navbat.json", "oflayn-xatolar.json"].map((f) => new OwnedList<Item>(io, f, me));
    await Promise.all(lists.map((l) => l.load()));
    assert.deepEqual(io.files[ORPHANS_FILE], {
      "oflayn-navbat.json": [{ id: "q1", kind: "deliver" }],
      "chat-navbat.json": [{ id: "c1", kind: "msg" }],
      "oflayn-xatolar.json": [{ id: "f1", kind: "deliver" }],
    });
    assert.deepEqual(io.files[FORMAT_MARKER], { "oflayn-navbat.json": 1, "chat-navbat.json": 1, "oflayn-xatolar.json": 1 });
    assert.equal(await orphanCount(io), 3);
  });

  it("serial: oldingi vazifa xato bersa ham keyingisi bajariladi", async () => {
    const io = memoryIo();
    await assert.rejects(serial(io, async () => Promise.reject(new Error("x"))));
    assert.equal(await serial(io, async () => 5), 5);
  });
});

describe("egasiz yozuvlar: «Men yaratganman — yuborish» / «Oʻchirish»", () => {
  type Fail = { action: Item; detail: string; employeeId?: number };
  const failAccess = {
    ownerOf: (f: Fail) => f.employeeId ?? f.action.employeeId,
    assign: (f: Fail, employeeId: number): Fail => ({ ...f, employeeId, action: { ...f.action, employeeId } }),
  };
  function legacyPhone() {
    // Oldingi versiyadan qolgan (egasiz) yozuvlar, ilova sessiyasiz ochildi
    const io = memoryIo({
      "oflayn-navbat.json": [{ id: "q1", kind: "expense" }, { id: "q2", kind: "photo" }],
      "oflayn-xatolar.json": [{ action: { id: "f1", kind: "deliver" }, detail: "rad" }],
    });
    const p = phone(io);
    const failed = new OwnedList<Fail>(io, "oflayn-xatolar.json", p.me, failAccess);
    const targets = [orphanTarget(p.list, (x) => x.id), orphanTarget(failed, (f) => f.action.id)];
    return { io, p, failed, targets };
  }

  it("eski formatdagi yozuvlar yoʻqolmaydi: kirgan xodim qabul qilsa — unga bogʻlanib yuboriladi", async () => {
    const { io, p, failed, targets } = legacyPhone();
    await p.list.load();
    await failed.load();
    assert.equal(await orphanCount(io), 3);
    p.state.me = 7; // kirdi
    p.list.reset();
    failed.reset();
    assert.equal(await claimOrphans(io, targets), 3);
    assert.equal(await orphanCount(io), 0);
    assert.deepEqual(io.files[ORPHANS_FILE], {});
    assert.deepEqual(io.files["oflayn-navbat.json"], [
      { id: "q1", kind: "expense", employeeId: 7 },
      { id: "q2", kind: "photo", employeeId: 7 },
    ]);
    assert.deepEqual(failed.current(), [{ action: { id: "f1", kind: "deliver", employeeId: 7 }, detail: "rad", employeeId: 7 }]);
    await p.flush();
    assert.deepEqual(p.sent, [{ id: "q1", as: 7 }, { id: "q2", as: 7 }]);
  });

  it("qayta bosilsa (yoki oraliqda uzilib qayta urinilsa) takrorlanmaydi", async () => {
    const { io, p, targets } = legacyPhone();
    await p.list.load();
    p.state.me = 7;
    p.list.reset();
    const snapshot = structuredClone(io.files[ORPHANS_FILE]);
    await claimOrphans(io, targets);
    io.files[ORPHANS_FILE] = snapshot; // egasizlar fayli tozalanmay qolgan (uzilish)
    await claimOrphans(io, targets);
    assert.equal((io.files["oflayn-navbat.json"] as Item[]).length, 2);
    assert.equal(await orphanCount(io), 0);
  });

  it("sessiyasiz qabul qilib boʻlmaydi — egasizlar saqlanadi", async () => {
    const { io, p, failed, targets } = legacyPhone();
    await p.list.load();
    await failed.load();
    await assert.rejects(claimOrphans(io, targets), SessionGoneError);
    assert.equal(await orphanCount(io), 3);
  });

  it("«Oʻchirish»: egasizlar oʻchiriladi va (rasmlarni tozalash uchun) qaytariladi; navbatdagi yozuvlarga tegilmaydi", async () => {
    const { io, p, failed } = legacyPhone();
    await p.list.load();
    await failed.load();
    p.state.me = 7;
    p.list.reset();
    await p.list.add({ id: "n1", kind: "deliver" });
    const removed = await discardOrphans(io);
    assert.deepEqual(Object.keys(removed).sort(), ["oflayn-navbat.json", "oflayn-xatolar.json"]);
    assert.equal(await orphanCount(io), 0);
    assert.deepEqual(io.files["oflayn-navbat.json"], [{ id: "n1", kind: "deliver", employeeId: 7 }]);
  });
});
