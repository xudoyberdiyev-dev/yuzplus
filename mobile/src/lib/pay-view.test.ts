import { test } from "node:test";
import assert from "node:assert/strict";
import { payStepView, debtApproval, defaultPay, planPayment, type PayInput } from "./pay-view.ts";

const due = 100_050n; // 1 000,50 soʻm
const base: PayInput = {
  mode: "full",
  method: "cash",
  cash: "",
  online: "",
  onlineMethod: null,
};

test("toʻliq naqd — aniq summa (tiyin bilan), qarz yoʻq", () => {
  const p = planPayment(due, base);
  assert.equal(p.error, null);
  assert.deepEqual(p.body, {
    cash: "1000.50",
    online: null,
    onlineMethod: null,
  });
  assert.equal(p.debt, 0n);
});

test("toʻliq online — usul majburiy", () => {
  assert.equal(planPayment(due, { ...base, method: "online" }).error, "needMethod");
  const p = planPayment(due, {
    ...base,
    method: "online",
    onlineMethod: "CLICK",
  });
  assert.deepEqual(p.body, {
    cash: null,
    online: "1000.50",
    onlineMethod: "CLICK",
  });
});

test("toʻliq aralash — online = qolgani; naqdsiz yoki toʻliq naqd — xato", () => {
  const p = planPayment(due, {
    ...base,
    method: "mixed",
    cash: "600",
    onlineMethod: "CARD",
  });
  assert.deepEqual(p.body, {
    cash: "600.00",
    online: "400.50",
    onlineMethod: "CARD",
  });
  assert.equal(
    planPayment(due, {
      ...base,
      method: "mixed",
      cash: "",
      onlineMethod: "CARD",
    }).error,
    "mixedBoth",
  );
  assert.equal(
    planPayment(due, {
      ...base,
      method: "mixed",
      cash: "1001",
      onlineMethod: "CARD",
    }).error,
    "over",
  );
});

test("qisman — qolgani qarzga; ortiqcha, nol va toʻliq — xato", () => {
  const p = planPayment(due, { ...base, mode: "partial", cash: "300" });
  assert.equal(p.error, null);
  assert.equal(p.debt, 70_050n);
  assert.equal(planPayment(due, { ...base, mode: "partial", cash: "" }).error, "zero");
  assert.equal(planPayment(due, { ...base, mode: "partial", cash: "2000" }).error, "over");
  assert.equal(planPayment(100_000n, { ...base, mode: "partial", cash: "1000" }).error, "notPartial");
  const mixed = planPayment(due, {
    ...base,
    mode: "partial",
    method: "mixed",
    cash: "200",
    online: "300",
    onlineMethod: "PAYME",
  });
  assert.deepEqual(mixed.body, {
    cash: "200.00",
    online: "300.00",
    onlineMethod: "PAYME",
  });
  assert.equal(mixed.debt, 50_050n);
});

test("toʻliq qarzga — hech narsa yuborilmaydi", () => {
  const p = planPayment(due, { ...base, mode: "debt", cash: "500" });
  assert.deepEqual(p.body, { cash: null, online: null, onlineMethod: null });
  assert.equal(p.debt, due);
});

test("boshlangʻich tanlov va naqd buyurtmada qarzga ruxsat", () => {
  assert.equal(defaultPay("CASH").mode, "full");
  assert.equal(defaultPay("TRANSFER").mode, "debt");
  assert.equal(debtApproval("TRANSFER", "debt", null), "none");
  assert.equal(debtApproval("CASH", "full", null), "none");
  assert.equal(debtApproval("CASH", "debt", null), "ask");
  assert.equal(debtApproval("CASH", "debt", "PENDING"), "pending");
  assert.equal(debtApproval("CASH", "debt", "APPROVED"), "approved");
  assert.equal(debtApproval("CASH", "debt", "REJECTED"), "rejected");
});

test("HV-5: toʻlov qadami xulosasi", () => {
  const due = 240000000n;
  assert.deepEqual(payStepView(planPayment(due, { mode: "full", method: "cash", cash: "", online: "", onlineMethod: null })), { label: "cash", amount: due });
  assert.deepEqual(payStepView(planPayment(due, { mode: "full", method: "online", cash: "", online: "", onlineMethod: "CLICK" })), { label: "online", amount: due });
  const mixed = payStepView(planPayment(due, { mode: "full", method: "mixed", cash: "1400000", online: "", onlineMethod: "CLICK" }));
  assert.equal(mixed.label, "mixed");
  assert.equal(mixed.amount, due);
  assert.deepEqual(payStepView(planPayment(due, { mode: "debt", method: "cash", cash: "", online: "", onlineMethod: null })), { label: "debt", amount: due });
  // qisman: 1 000 000 naqd — qolgani qarzga
  assert.deepEqual(payStepView(planPayment(due, { mode: "partial", method: "cash", cash: "1000000", online: "", onlineMethod: null })), { label: "cash", amount: 100000000n });
  // xatolar: qisman nol, aralashda naqd boʻsh, ortiqcha summa
  assert.equal(payStepView(planPayment(due, { mode: "partial", method: "cash", cash: "", online: "", onlineMethod: null })).label, "check");
  assert.equal(payStepView(planPayment(due, { mode: "full", method: "mixed", cash: "", online: "", onlineMethod: "CLICK" })).label, "check");
  assert.equal(payStepView(planPayment(due, { mode: "partial", method: "cash", cash: "9000000", online: "", onlineMethod: null })).label, "check");
});
