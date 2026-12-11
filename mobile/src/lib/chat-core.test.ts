import assert from "node:assert/strict";
import { test } from "node:test";
import { formatDuration, keepOnError, pendingFor, voiceFile, type Outgoing } from "./chat-core.ts";

test("voiceFile: m4a/aac turini aniqlaydi", () => {
  assert.deepEqual(voiceFile("file:///a/rec.m4a"), { uri: "file:///a/rec.m4a", name: "ovozli-xabar.m4a", type: "audio/mp4" });
  assert.equal(voiceFile("file:///a/rec.aac").type, "audio/aac");
});

test("formatDuration", () => {
  assert.equal(formatDuration(0), "0:00");
  assert.equal(formatDuration(65_400), "1:05");
  assert.equal(formatDuration(120_000), "2:00");
});

test("pendingFor: faqat shu suhbat, vaqt tartibida", () => {
  const o = (id: string, threadId: number, at: string): Outgoing => ({ id, threadId, body: id, file: null, at });
  const list = [o("b", 1, "2026-12-12T10:01:00Z"), o("x", 2, "2026-12-12T10:00:00Z"), o("a", 1, "2026-12-12T10:00:00Z")];
  assert.deepEqual(pendingFor(list, 1).map((x) => x.id), ["a", "b"]);
});

test("keepOnError: internet yoʻq yoki server xatosi — navbatda qoladi", () => {
  assert.equal(keepOnError(0), true);
  assert.equal(keepOnError(503), true);
  assert.equal(keepOnError(400), false);
  assert.equal(keepOnError(403), false);
});
