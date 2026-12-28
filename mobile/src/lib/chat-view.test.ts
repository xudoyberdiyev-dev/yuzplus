import assert from "node:assert/strict";
import { test } from "node:test";
import type { components } from "./api-schema";
import { initials, listTime, readMark, threadName, unreadBadge } from "./chat-view.ts";

type ThreadSummary = components["schemas"]["ThreadSummary"];

function th(p: Partial<ThreadSummary>): ThreadSummary {
  return { id: 1, audience: "PERSON", kind: "DIRECT", lastMessageAt: "2026-12-20T05:00:00Z", others: [], participantCount: 2, unread: 0, ...p } as ThreadSummary;
}
const t = () => "Guruh";

test("threadName: shaxs, hujjat, rol, filial, guruh", () => {
  assert.equal(threadName(th({ others: [{ id: 2, fullName: "Karimov Aziz" }] }), t), "Karimov Aziz");
  assert.equal(threadName(th({}), t), "—");
  assert.equal(threadName(th({ audience: "DOC", kind: "DOC", doc: { number: "BY-TSH-000355" } as ThreadSummary["doc"] }), t), "BY-TSH-000355");
  assert.equal(threadName(th({ audience: "ROLE", kind: "GROUP", audienceRoleName: "Operator" }), t), "Operator");
  assert.equal(threadName(th({ audience: "BRANCH", kind: "GROUP" }), t), "Guruh");
  assert.equal(
    threadName(th({ audience: "PEOPLE", kind: "GROUP", others: ["A", "B", "C", "D"].map((n, i) => ({ id: i, fullName: n })) }), t),
    "A, B, C",
  );
  assert.equal(threadName(th({ audience: "PEOPLE", kind: "GROUP" }), t), "Guruh");
});

test("initials", () => {
  assert.equal(initials("Karimov Aziz"), "KA");
  assert.equal(initials("Rahimov Bekzod Olimovich"), "RB");
  assert.equal(initials("operator"), "O");
  assert.equal(initials("BY-TSH-000355"), "B");
  assert.equal(initials("000355"), "0");
  assert.equal(initials("  "), "—");
});

test("listTime: bugun — vaqt, boshqa kun — sana", () => {
  const now = new Date("2026-12-20T10:00:00+05:00");
  assert.equal(listTime("2026-12-20T08:42:00+05:00", now), "08:42");
  assert.equal(listTime("2026-12-04T08:42:00+05:00", now), "04.12");
});

test("unreadBadge", () => {
  assert.equal(unreadBadge(0), null);
  assert.equal(unreadBadge(5), "5");
  assert.equal(unreadBadge(99), "99");
  assert.equal(unreadBadge(150), "99+");
});

test("readMark: hammasi oʻqigan — read", () => {
  assert.equal(readMark({ readCount: 1, recipientCount: 1 }), "read");
  assert.equal(readMark({ readCount: 1, recipientCount: 3 }), "sent");
  assert.equal(readMark({ readCount: 0, recipientCount: 0 }), "sent");
});
