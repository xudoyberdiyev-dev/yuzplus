import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { claimOrphans, discardOrphans, drain, OwnedList, orphanCount, orphanTarget, serial, SessionGoneError, wipeLocal, type LocalIo, type ReadResult } from "./owned-list.ts";
import { FORMAT_MARKER, ORPHANS_FILE, ORPHANS_TEMP, type OwnerAccess } from "./owner-core.ts";
import { atomicIo } from "./local-io.ts";
import { textFs } from "./text-fs.testing.ts";

type Item = { id: string; kind: string; employeeId?: number };

function memoryIo(files: Record<string, unknown> = {}): LocalIo & { files: Record<string, unknown> } {
  return {
    files,
    async read<T>(name: string, fallback: T): Promise<T> {
      return name in files ? (structuredClone(files[name]) as T) : fallback;
    },
    async inspect<T>(name: string): Promise<ReadResult<T>> {
      return name in files ? { state: "ok", value: structuredClone(files[name]) as T } : { state: "missing" };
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
    async inspect<T>(name: string): Promise<ReadResult<T>> {
      const v = await io.inspect<T>(name);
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
    assert.equal(await claimOrphans(io, targets), 2); // xatolar roʻyxati sessiyasiz yuklanmagan — egasizlarda faqat navbat
    io.files[ORPHANS_FILE] = snapshot; // egasizlar fayli tozalanmay qolgan (uzilish)
    assert.equal(await claimOrphans(io, targets), 0, "qayta qoʻshilmadi — soni ham 0");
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

/** Oʻqish/yozish har safar navbatni boʻshatadi — parallel amallar aralashadi (telefondagi asinxron fayl kabi). */
function yieldingIo(files: Record<string, unknown> = {}): LocalIo & { files: Record<string, unknown>; failWrite?: (name: string) => boolean } {
  const io: LocalIo & { files: Record<string, unknown>; failWrite?: (name: string) => boolean } = {
    files,
    async read<T>(name: string, fallback: T): Promise<T> {
      await new Promise((r) => setTimeout(r, 1));
      return name in files ? (structuredClone(files[name]) as T) : fallback;
    },
    async inspect<T>(name: string): Promise<ReadResult<T>> {
      await new Promise((r) => setTimeout(r, 1));
      return name in files ? { state: "ok", value: structuredClone(files[name]) as T } : { state: "missing" };
    },
    async write(name: string, value: unknown): Promise<void> {
      await new Promise((r) => setTimeout(r, 1));
      if (io.failWrite?.(name)) throw new Error("ilova yopildi");
      files[name] = structuredClone(value);
    },
  };
  return io;
}

describe("poyga: yuklanmagan navbatda rewrite va parallel load()+add()", () => {
  it("add yozuvi yoʻqolmaydi, rewrite ham qoʻllanadi (rewrite turli paytda boshlansa ham)", async () => {
    for (const delay of [0, 1, 2, 3, 4, 5, 6, 8]) {
      const io = yieldingIo({
        "oflayn-navbat.json": [{ id: "a", kind: "deliver", employeeId: 7 }],
        [FORMAT_MARKER]: { "oflayn-navbat.json": 1 },
      });
      const p = phone(io);
      p.state.me = 7;
      const adding = p.list.load().then(() => p.list.add({ id: "b", kind: "photo" }));
      await new Promise((r) => setTimeout(r, delay));
      const removing = p.list.rewrite((xs) => xs.filter((x) => x.id !== "a"));
      await Promise.all([adding, removing]);
      const fresh = phone(io);
      fresh.state.me = 7;
      assert.deepEqual(await fresh.list.load(), [{ id: "b", kind: "photo", employeeId: 7 }], `kechikish ${delay} ms`);
    }
  });

  it("bir nechta parallel add + rewrite — hammasi faylda", async () => {
    const io = yieldingIo({ [FORMAT_MARKER]: { "oflayn-navbat.json": 1 } });
    const p = phone(io);
    p.state.me = 7;
    await Promise.all([
      p.list.add({ id: "1", kind: "deliver" }),
      p.list.rewrite((xs) => xs),
      p.list.add({ id: "2", kind: "deliver" }),
      p.list.rewrite((xs) => xs),
      p.list.add({ id: "3", kind: "deliver" }),
    ]);
    const ids = (io.files["oflayn-navbat.json"] as Item[]).map((x) => x.id).sort();
    assert.deepEqual(ids, ["1", "2", "3"]);
  });
});

describe("koʻchirish uzilsa (belgi yozilmay ilova yopildi)", () => {
  it("keyingi ishga tushishda egasizlar takror qoʻshilmaydi", async () => {
    const io = yieldingIo({ "oflayn-navbat.json": [{ id: "1", kind: "deliver" }, { id: "2", kind: "photo" }] });
    io.failWrite = (name) => name === "oflayn-navbat.json"; // egasizlar yozildi, navbat va belgi — yoʻq
    const first = phone(io);
    await assert.rejects(first.list.load());
    assert.equal(await orphanCount(io), 2);
    io.failWrite = undefined;
    const second = phone(io); // qayta ishga tushish
    assert.deepEqual(await second.list.load(), []);
    assert.equal(await orphanCount(io), 2, "takrorlanmadi");
    assert.deepEqual(io.files[FORMAT_MARKER], { "oflayn-navbat.json": 1 });
  });

  it("qabul qilish: roʻyxatda bir xil key ikki marta boʻlsa ham navbatga bir marta, soni haqiqiy", async () => {
    const io = memoryIo({
      [FORMAT_MARKER]: { "oflayn-navbat.json": 1 },
      [ORPHANS_FILE]: { "oflayn-navbat.json": [{ id: "x", kind: "deliver" }, { id: "x", kind: "deliver" }, { id: "y", kind: "photo" }] },
    });
    const p = phone(io);
    p.state.me = 7;
    assert.equal(await claimOrphans(io, [orphanTarget(p.list, (x) => x.id)]), 2);
    await p.flush();
    assert.deepEqual(p.sent, [{ id: "x", as: 7 }, { id: "y", as: 7 }], "ikki marta yuborilmadi");
    assert.equal(await orphanCount(io), 0);
  });
});

// 3-tekshiruv: fayl yozish tartibi (ilova istalgan await oraligʻida yopilishi mumkin)
type Rejected = { action: Item; detail: string; employeeId?: number };
const rejectedOwner: OwnerAccess<Rejected> = {
  ownerOf: (f) => f.employeeId ?? f.action.employeeId,
  assign: (f, employeeId) => ({ ...f, employeeId, action: { ...f.action, employeeId } }),
};
const QF = "oflayn-navbat.json";
const FF = "oflayn-xatolar.json";

describe("server rad etgan yozuv xatolar fayliga navbatdan chiqishdan OLDIN yoziladi", () => {
  function setup() {
    const io = yieldingIo({ [FORMAT_MARKER]: { [QF]: 1, [FF]: 1 } });
    const p = phone(io);
    p.state.me = 7;
    const failed = new OwnedList<Rejected>(io, FF, p.me, rejectedOwner);
    const reject = (failedList: OwnedList<Rejected>) =>
      drain(p.list, p.me, (x) => x.id, async (x) => {
        await failedList.append({ action: x, detail: "409", employeeId: x.employeeId }, (f) => f.action.id);
        return "done";
      });
    return { io, p, failed, reject };
  }

  it("navbatdan olib tashlash yozilmay ilova yopilsa — rad etilgan yozuv yoʻqolmaydi", async () => {
    const { io, p, failed, reject } = setup();
    await failed.load();
    await p.list.add({ id: "a", kind: "deliver" });
    io.failWrite = (name) => name === QF;
    await assert.rejects(reject(failed));
    io.failWrite = undefined;
    const again = new OwnedList<Rejected>(io, FF, p.me, rejectedOwner); // qayta ishga tushish
    assert.deepEqual((await again.load()).map((f) => f.action.id), ["a"]);
  });

  it("qayta yuborilib yana rad etilsa — xatolar roʻyxatida takrorlanmaydi", async () => {
    const { io, p, failed, reject } = setup();
    await failed.load();
    await p.list.add({ id: "a", kind: "deliver" });
    io.failWrite = (name) => name === QF;
    await assert.rejects(reject(failed));
    io.failWrite = undefined;
    // qayta ishga tushish: navbatda qolgan yozuv yana yuboriladi va yana rad etiladi
    const q2 = phone(io);
    q2.state.me = 7;
    const f2 = new OwnedList<Rejected>(io, FF, q2.me, rejectedOwner);
    await drain(q2.list, q2.me, (x) => x.id, async (x) => {
      await f2.append({ action: x, detail: "409", employeeId: x.employeeId }, (f) => f.action.id);
      return "done";
    });
    assert.deepEqual(io.files[QF], []);
    assert.deepEqual((io.files[FF] as Rejected[]).map((f) => f.action.id), ["a"]);
  });

  it("xatolar roʻyxati yuklanmagan (shu orada qayta oʻqilgan) boʻlsa ham faylga tushadi, begona yozuv saqlanadi", async () => {
    const { io, p, failed, reject } = setup();
    io.files[FF] = [{ action: { id: "b", kind: "deliver", employeeId: 8 }, detail: "x", employeeId: 8 }];
    await p.list.add({ id: "a", kind: "deliver" });
    failed.reset();
    await reject(failed);
    assert.deepEqual((io.files[FF] as Rejected[]).map((f) => f.action.id), ["b", "a"]);
    assert.deepEqual((await failed.load()).map((f) => f.action.id), ["a"]);
  });
});

describe("navbatdagi rasmlar navbat fayli qayta yozilgandan KEYIN oʻchiriladi", () => {
  it("oʻchirish chaqirilganda faylda yozuv yoʻq", async () => {
    const io = memoryIo({ [FORMAT_MARKER]: { [QF]: 1 } });
    const p = phone(io);
    p.state.me = 1;
    await p.list.add({ id: "a", kind: "photo" });
    const seen: { id: string; file: unknown }[] = [];
    await drain(p.list, p.me, (x) => x.id, async () => "done", { removed: (x) => seen.push({ id: x.id, file: structuredClone(io.files[QF]) }) });
    assert.deepEqual(seen, [{ id: "a", file: [] }]);
  });

  it("navbat fayli yozilmasa (ilova yopildi) — rasm oʻchirilmaydi, yozuv keyin qayta yuboriladi", async () => {
    const io = yieldingIo({ [FORMAT_MARKER]: { [QF]: 1 } });
    const p = phone(io);
    p.state.me = 1;
    await p.list.add({ id: "a", kind: "photo" });
    io.failWrite = (name) => name === QF;
    const removed: string[] = [];
    await assert.rejects(drain(p.list, p.me, (x) => x.id, async () => "done", { removed: (x) => removed.push(x.id) }));
    assert.deepEqual(removed, []);
  });
});

describe("chiqishda tozalash (wipeLocal) yozish navbatida", () => {
  it("navbatdagi rewrite/save tozalashdan keyin faylni qayta tiklamaydi", async () => {
    const io = yieldingIo({ [FORMAT_MARKER]: { [QF]: 1 }, [QF]: [{ id: "a", kind: "deliver", employeeId: 1 }] });
    const p = phone(io);
    p.state.me = 1;
    await p.list.load();
    const pending = p.list.rewrite((xs) => xs.map((x) => ({ ...x, kind: "photo" })));
    const wiped = wipeLocal(io, [p.list], async () => {
      delete io.files[QF];
    });
    const late = p.list.save();
    await Promise.all([pending, wiped, late]);
    assert.equal(QF in io.files, false, "tozalangan fayl qayta yozilmadi");
  });

  it("tozalash xato bersa ham yozish navbati davom etadi", async () => {
    const io = memoryIo();
    await assert.rejects(
      wipeLocal(io, [], () => {
        throw new Error("papka oʻqilmadi");
      }),
    );
    assert.equal(await serial(io, async () => 5), 5);
  });
});

describe("egasizlar fayli: yangi holat avval xavfsiz yoziladi", () => {
  /** Asosiy egasizlar faylini yozish yarmida uziladi (fayl buzilib qoladi). */
  function tornIo(files: Record<string, unknown>) {
    const io = yieldingIo(files);
    const write = io.write.bind(io);
    let torn = true;
    io.write = async (name, value) => {
      if (torn && name === ORPHANS_FILE) {
        io.files[name] = "{\"oflayn-nav"; // yarim yozilgan JSON
        throw new Error("ilova yopildi");
      }
      await write(name, value);
    };
    return { io, heal: () => (torn = false) };
  }

  it("boshqa navbat koʻchirilayotganda uzilsa — avvalgi egasizlar yoʻqolmaydi", async () => {
    const { io, heal } = tornIo({
      [FORMAT_MARKER]: { [QF]: 1 },
      [ORPHANS_FILE]: { [QF]: [{ id: "a", kind: "deliver" }] },
      "chat-navbat.json": [{ id: "c", kind: "chat" }],
    });
    const chat = phone(io, "chat-navbat.json");
    await assert.rejects(chat.list.load());
    heal();
    assert.equal(await orphanCount(io), 2);
  });

  it("qabul qilishda chiqarish uzilsa — boshqa navbatning egasizlari yoʻqolmaydi", async () => {
    const { io, heal } = tornIo({
      [FORMAT_MARKER]: { [QF]: 1, "chat-navbat.json": 1 },
      [ORPHANS_FILE]: { [QF]: [{ id: "a", kind: "deliver" }], "chat-navbat.json": [{ id: "c", kind: "chat" }] },
    });
    const p = phone(io);
    p.state.me = 7;
    await assert.rejects(claimOrphans(io, [orphanTarget(p.list, (x) => x.id)]));
    heal();
    assert.equal(await orphanCount(io), 1, "chat egasizi saqlandi");
    assert.deepEqual((await p.list.load()).map((x) => x.id), ["a"], "qabul qilingani navbatda");
    assert.equal(await claimOrphans(io, [orphanTarget(p.list, (x) => x.id)]), 0, "qayta bosilsa takrorlanmaydi");
  });

  it("oxirgi holat oʻqiladi: asosiy fayl butun boʻlsa — u, oraliq fayl eskirgan boʻlsa ham", async () => {
    const io = memoryIo({ [ORPHANS_FILE]: { [QF]: [{ id: "a" }] }, [ORPHANS_TEMP]: { [QF]: [{ id: "a" }, { id: "b" }] } });
    assert.equal(await orphanCount(io), 1);
  });

  it("asosiy fayl yoʻq (chiqishda oʻchirilgan) — qolib ketgan oraliq fayl egasizlarni tiklamaydi", async () => {
    const io = memoryIo({ [ORPHANS_TEMP]: { [QF]: [{ id: "a" }] } });
    assert.equal(await orphanCount(io), 0);
  });
});

// 4-tekshiruv
describe("egasizlar asosiy fayli buzilgan (real oʻqish kabi: JSON xato)", () => {
  it("«yoʻq» deb hisoblanmaydi — oraliq fayldan tiklanadi va keyingi yozish eskilarini oʻchirmaydi", async () => {
    const fs = textFs({
      [FORMAT_MARKER]: JSON.stringify({ [QF]: 1 }),
      [ORPHANS_FILE]: '{"oflayn-navbat.json":[{"id":"a"', // buzilgan, oraliq nusxasi yoʻq
      [ORPHANS_TEMP]: JSON.stringify({ [QF]: [{ id: "a", kind: "deliver" }] }),
      "chat-navbat.json": JSON.stringify([{ id: "c", kind: "chat" }]),
    });
    const io = atomicIo(fs);
    assert.equal(await orphanCount(io), 1);
    const chat = phone(io, "chat-navbat.json");
    await chat.list.load(); // sessiyasiz koʻchirish — egasizlar faylini qayta yozadi
    assert.deepEqual(JSON.parse(fs.files[ORPHANS_FILE]), { [QF]: [{ id: "a", kind: "deliver" }], "chat-navbat.json": [{ id: "c", kind: "chat" }] });
  });

  it("haqiqatan yoʻq — boʻsh (qolib ketgan oraliq fayl tiklanmaydi)", async () => {
    const io = atomicIo(textFs({ [ORPHANS_TEMP]: JSON.stringify({ [QF]: [{ id: "a" }] }) }));
    assert.equal(await orphanCount(io), 0);
  });
});

describe("«Oʻchirish»: navbatga allaqachon olingan yozuvlarning fayllari saqlanadi", () => {
  it("qabul qilish egasizlardan chiqarishdan oldin uzilgan boʻlsa — yozuv navbatda qoladi, fayllari qaytarilmaydi", async () => {
    const io = yieldingIo({
      [FORMAT_MARKER]: { [QF]: 1 },
      [ORPHANS_FILE]: { [QF]: [{ id: "a", kind: "photo" }], "chat-navbat.json": [{ id: "c", kind: "chat" }] },
    });
    const p = phone(io);
    p.state.me = 7;
    const target = orphanTarget(p.list, (x) => x.id);
    io.failWrite = (name) => name === ORPHANS_TEMP || name === ORPHANS_FILE;
    await assert.rejects(claimOrphans(io, [target])); // navbatga yozildi, egasizlardan chiqarilmadi — ilova yopildi
    io.failWrite = undefined;
    const removed = await discardOrphans(io, [target]);
    assert.deepEqual(removed, { [QF]: [], "chat-navbat.json": [{ id: "c", kind: "chat" }] }, "navbatdagi yozuvning fayllari oʻchirilmaydi");
    assert.equal(await orphanCount(io), 0);
    assert.deepEqual((io.files[QF] as Item[]).map((x) => x.id), ["a"]);
  });

  it("boshqa xodim navbatidagi (begona) yozuv ham himoyalanadi", async () => {
    const io = memoryIo({
      [FORMAT_MARKER]: { [QF]: 1 },
      [QF]: [{ id: "a", kind: "photo", employeeId: 8 }],
      [ORPHANS_FILE]: { [QF]: [{ id: "a", kind: "photo" }] },
    });
    const p = phone(io);
    assert.deepEqual(await discardOrphans(io, [orphanTarget(p.list, (x) => x.id)]), { [QF]: [] });
  });

  it("koʻchirish uzilib, keyin sessiya bilan navbatga bogʻlangan yozuvlar egasizlar faylidan chiqariladi", async () => {
    const io = yieldingIo({ [QF]: [{ id: "a", kind: "photo" }] });
    io.failWrite = (name) => name === QF; // sessiyasiz: egasizlar yozildi, navbat va belgi — yoʻq
    const first = phone(io);
    await assert.rejects(first.list.load());
    assert.equal(await orphanCount(io), 1);
    io.failWrite = undefined;
    const second = phone(io);
    second.state.me = 7;
    assert.deepEqual((await second.list.load()).map((x) => x.id), ["a"]);
    assert.equal(await orphanCount(io), 0, "endi egasiz emas");
    assert.deepEqual(await discardOrphans(io, [orphanTarget(second.list, (x) => x.id)]), {});
  });
});

describe("chiqishda tozalangandan keyin xatolar fayli qayta yaratilmaydi", () => {
  it("append «tirik» emas boʻlsa yozmaydi (yozish navbatida qayta tekshiriladi)", async () => {
    const io = yieldingIo({ [FORMAT_MARKER]: { [QF]: 1, [FF]: 1 } });
    const p = phone(io);
    p.state.me = 7;
    const failed = new OwnedList<Rejected>(io, FF, p.me, rejectedOwner);
    await failed.load();
    await p.list.add({ id: "a", kind: "deliver" });
    let appended: boolean | undefined;
    await drain(p.list, p.me, (x) => x.id, async (x, alive) => {
      const wiped = wipeLocal(io, [p.list, failed], async () => {
        delete io.files[QF];
        delete io.files[FF];
      }); // chiqish (tasdiq bilan) rad javobi kelgan paytda
      appended = await failed.append({ action: x, detail: "409", employeeId: x.employeeId }, (f) => f.action.id, alive);
      await wiped;
      return appended ? "done" : "stop";
    });
    assert.equal(appended, false);
    assert.equal(FF in io.files, false, "xatolar fayli qayta yaratilmadi");
  });
});

describe("drain boshqa xodimni koʻrsa", () => {
  it("bogʻliq roʻyxatlar ham qayta saralanadi (switched)", async () => {
    const io = memoryIo({ [FORMAT_MARKER]: { [QF]: 1, [FF]: 1 } });
    const p = phone(io);
    p.state.me = 7;
    const failed = new OwnedList<Rejected>(io, FF, p.me, rejectedOwner);
    await failed.load();
    await p.list.add({ id: "a", kind: "deliver" });
    p.state.me = 8; // reload'siz B kirdi
    let switched = 0;
    await drain(p.list, p.me, (x) => x.id, async () => "done", {
      switched: () => {
        switched++;
        failed.reset();
      },
    });
    assert.equal(switched, 1);
    assert.equal(failed.loadedFor, null);
    assert.deepEqual((io.files[QF] as Item[]).map((x) => x.id), ["a"], "A yozuvi B nomidan yuborilmadi");
  });
});
