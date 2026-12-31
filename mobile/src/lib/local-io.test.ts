import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { atomicIo } from "./local-io.ts";
import { textFs } from "./text-fs.testing.ts";
import { OwnedList } from "./owned-list.ts";
import { FORMAT_MARKER } from "./owner-core.ts";

describe("atomik yozish (navbat fayllari)", () => {
  it("yozish yarmida ilova yopilsa — eski holat butun qoladi", async () => {
    const fs = textFs();
    const io = atomicIo(fs);
    await io.write("q.json", [1, 2]);
    fs.crash = (op, name) => op === "write" && name === "q.json.yangi";
    await assert.rejects(io.write("q.json", [1, 2, 3]));
    assert.deepEqual(await io.read("q.json", []), [1, 2]);
  });

  it("koʻchirish oraligʻida (asosiy fayl oʻchgan) ilova yopilsa — yangi holat oraliq fayldan oʻqiladi", async () => {
    const fs = textFs();
    const io = atomicIo(fs);
    await io.write("q.json", [1]);
    fs.crash = (op) => op === "move";
    await assert.rejects(io.write("q.json", [1, 2]));
    assert.equal("q.json" in fs.files, false);
    assert.deepEqual(await io.inspect("q.json"), { state: "ok", value: [1, 2] });
  });

  it("uch holat: yoʻq, buzilgan (JSON xato yoki oʻqib boʻlmadi), qiymat", async () => {
    const fs = textFs({ "b.json": '[{"id":"a"' });
    const io = atomicIo(fs);
    assert.deepEqual(await io.inspect("y.json"), { state: "missing" });
    assert.deepEqual(await io.inspect("b.json"), { state: "corrupt" });
    assert.deepEqual(await io.read("b.json", ["fallback"]), ["fallback"]);
    await io.write("v.json", { a: 1 });
    assert.deepEqual(await io.inspect("v.json"), { state: "ok", value: { a: 1 } });
    fs.failRead = true;
    assert.deepEqual(await io.inspect("v.json"), { state: "corrupt" });
  });

  it("navbat: keyingi yozuvni qoʻshish yarmida uzilsa — avvalgi yozuvlar «[]» boʻlib yoʻqolmaydi", async () => {
    const fs = textFs();
    const io = atomicIo(fs);
    await io.write(FORMAT_MARKER, { "oflayn-navbat.json": 1 });
    const me = async () => 7;
    const q = new OwnedList<{ id: string; employeeId?: number }>(io, "oflayn-navbat.json", me);
    await q.add({ id: "a" });
    fs.crash = (op, name) => op === "write" && name.startsWith("oflayn-navbat.json");
    await assert.rejects(q.add({ id: "b" }));
    fs.crash = undefined;
    const again = new OwnedList<{ id: string; employeeId?: number }>(io, "oflayn-navbat.json", me); // qayta ishga tushish
    assert.deepEqual((await again.load()).map((x) => x.id), ["a"]);
  });
});
