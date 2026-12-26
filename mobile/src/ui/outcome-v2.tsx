import { useState } from "react";
import { KeyboardAvoidingView, Modal, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Check, Minus, Plus } from "lucide-react-native";
import { useT, type MessageKey } from "../i18n";
import { ApiError } from "../lib/api";
import { formatTiyinAuto, toTiyin } from "../lib/format";
import { returnedAmount } from "../lib/stop-view";
import { sendOutcome } from "../lib/queue";
import { SessionGoneError } from "../lib/owned-list";
import { recordPoint } from "../lib/location";
import { qtyInputText, formatQty, parseQty, stepQty } from "../lib/qty";
import { partial, requestDebt, stopLinesScaled, undeliver } from "../lib/trips";
import { debtApproval, defaultPay, planPayment, type PayInput } from "../lib/pay-view";
import type { TripStop } from "../lib/trip-view";
import { useAsync } from "../lib/use-async";
import { PaymentV2 } from "./payment-v2";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { StateError, StateLoading } from "./states-v2";
import { Btn, Card, Header, Segmented, v2text } from "./v2";

// HV-5 (3-qism): «Qisman yetkazish» / «Yetkazilmadi» v2 (dizayn: 09 Qisman). Mantiq — OutcomeSheet bilan aynan bir xil:
// qatorlar (stopLines), qaytgan miqdor, toʻlov (planPayment/debtApproval), partial/undeliver + sendOutcome (oflayn navbat), recordPoint.
// Faqat koʻrinish: toʻliq ekran, ranglar useTheme().p dan.

const REASONS = ["closed", "noMoney", "notOrdered", "noAddress", "other"] as const;
type Reason = (typeof REASONS)[number];
type Tab = "partial" | "undelivered";

export function OutcomeV2({
  tripId,
  stop,
  initialTab,
  onClose,
  onDone,
  onReload,
  onReceipt,
  receipt,
}: {
  tripId: number;
  stop: TripStop;
  initialTab: "partial" | "undelivered";
  onClose: () => void;
  onDone: () => void;
  onReload: () => void;
  onReceipt: () => void;
  receipt: boolean;
}) {
  const { t } = useT();
  const { p } = useTheme();
  const insets = useSafeAreaInsets();
  const [tab, setTab] = useState<Tab>(initialTab);
  // KS5-5: qatorlar aniqlik bilan (kg/l — «1,5»); kasr maydonida yozilayotgan matn alohida saqlanadi
  const lines = useAsync(() => stopLinesScaled(tripId, stop.id));
  const [returned, setReturned] = useState<Record<number, number>>({});
  const [typed, setTyped] = useState<Record<number, string | undefined>>({});
  const [reason, setReason] = useState<Reason | null>(null);
  const [other, setOther] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [pay, setPay] = useState<PayInput | null>(null);

  const back = returnedAmount(lines.data ?? [], returned);
  const pays = toTiyin(stop.total) - back;
  const anyReturned = Object.values(returned).some((q) => q > 0);
  const payValue = pay ?? defaultPay(stop.paymentType);
  const plan = planPayment(pays > 0n ? pays : 0n, payValue);
  const approval = debtApproval(stop.paymentType, payValue.mode, stop.debtRequest);
  const payBlocked = plan.error !== null || approval === "ask" || approval === "pending" || approval === "rejected";
  const reasonText = reason === "other" ? other.trim() : reason ? t(`sheet.reasons.${reason}` as MessageKey) : "";

  async function submit() {
    setBusy(true);
    setError(null);
    try {
      const body = (lines.data ?? []).map((l) => ({ saleLineId: l.id, qty: Math.min(returned[l.id] ?? 0, l.qty) })).filter((l) => l.qty > 0);
      // HD2: toʻlov (taxminiy qoldiqdan; server oshib ketsa rad etadi)
      const payBody = plan.body;
      void recordPoint(tripId, stop.id, tab === "partial" ? "PARTIAL" : "UNDELIVERED");
      // EQ3: shu bekat rasmi navbatda boʻlsa — natija ham navbatga (rasmdan keyin); internet yoʻq — navbatga
      if (tab === "partial")
        await sendOutcome({ kind: "partial", tripId, stopId: stop.id, reason: t("sheet.partialReason"), lines: body, ...payBody }, () =>
          partial(tripId, stop.id, t("sheet.partialReason"), body, payBody),
        );
      else await sendOutcome({ kind: "undeliver", tripId, stopId: stop.id, reason: reasonText }, () => undeliver(tripId, stop.id, reasonText));
      onDone();
    } catch (e) {
      setError(
        e instanceof SessionGoneError
          ? t("common.sessionGone")
          : e instanceof ApiError && e.problem.status > 0 && e.problem.detail
            ? e.problem.detail
            : t("common.saveError"),
      );
      setBusy(false);
    }
  }

  const partialTab = tab === "partial";
  return (
    <Modal animationType="slide" onRequestClose={onClose}>
      <KeyboardAvoidingView style={{ flex: 1, backgroundColor: p.bg }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
        <Header
          title={t(partialTab ? "hv.outcome.partialTitle" : "hv.outcome.undeliveredTitle")}
          sub={t(partialTab ? "hv.outcome.partialSub" : "hv.outcome.undeliveredSub", { customer: stop.customer })}
          back={onClose}
          statusBar={false}
        />
        <ScrollView contentContainerStyle={st.body} keyboardShouldPersistTaps="handled">
          <Segmented<Tab>
            value={tab}
            options={[
              { value: "partial", label: t("sheet.partialTab") },
              { value: "undelivered", label: t("sheet.undeliveredTab") },
            ]}
            onChange={setTab}
          />
          {partialTab ? (
            <>
              <View style={[st.between, { marginTop: 4 }]}>
                <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.outcome.qtyTitle")}</Text>
                <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.outcome.qtyCol")}</Text>
              </View>
              {lines.loading && !lines.data ? (
                <StateLoading label={t("hv.state.linesLoading")} />
              ) : lines.error && !lines.data ? (
                <StateError retry={() => void lines.reload()} />
              ) : (
                (lines.data ?? []).map((l) => {
                  const n = returned[l.id] ?? 0;
                  return (
                    <Card key={l.id} style={st.line}>
                      <View style={st.row}>
                        <View style={{ flex: 1, minWidth: 0 }}>
                          <Text style={[v2text.strong, { color: p.text, fontSize: 14 }]}>{l.product}</Text>
                          <Text style={[v2text.lab, { color: p.text2 }]}>{l.scale > 0
                              ? t("sheet.lineFrac", { qty: formatQty(l.qty, l.scale), unit: l.unit ?? "", price: formatTiyinAuto(toTiyin(l.price)) })
                              : t("sheet.line", { qty: l.qty, price: formatTiyinAuto(toTiyin(l.price)) })}</Text>
                        </View>
                        <View style={[st.row, { gap: 6 }]}>
                          <Pressable
                            accessibilityRole="button"
                            accessibilityLabel={t("hv.outcome.dec", { product: l.product })}
                            accessibilityState={{ disabled: n <= 0 }}
                            disabled={n <= 0}
                            onPress={() => {
                              setTyped({ ...typed, [l.id]: undefined });
                              setReturned({ ...returned, [l.id]: stepQty(n, -1, l.qty, l.scale) });
                            }}
                            hitSlop={4}
                            style={(s) => [st.step, { borderColor: p.line, backgroundColor: p.card }, (s.pressed || n <= 0) && { opacity: 0.5 }]}
                          >
                            <Minus size={18} strokeWidth={1.5} color={p.text} />
                          </Pressable>
                          <TextInput
                            accessibilityLabel={t("hv.outcome.qtyInput", { product: l.product })}
                            value={qtyInputText(n, l.scale, typed[l.id])}
                            onChangeText={(v) => {
                              setTyped({ ...typed, [l.id]: v });
                              setReturned({ ...returned, [l.id]: parseQty(v, l.scale, l.qty) });
                            }}
                            keyboardType={l.scale > 0 ? "decimal-pad" : "number-pad"}
                            selectTextOnFocus
                            style={[st.qty, { color: n > 0 ? p.warn : p.text }]}
                          />
                          <Pressable
                            accessibilityRole="button"
                            accessibilityLabel={t("hv.outcome.inc", { product: l.product })}
                            accessibilityState={{ disabled: n >= l.qty }}
                            disabled={n >= l.qty}
                            onPress={() => {
                              setTyped({ ...typed, [l.id]: undefined });
                              setReturned({ ...returned, [l.id]: stepQty(n, 1, l.qty, l.scale) });
                            }}
                            hitSlop={4}
                            style={(s) => [st.step, { borderColor: p.line, backgroundColor: p.card }, (s.pressed || n >= l.qty) && { opacity: 0.5 }]}
                          >
                            <Plus size={18} strokeWidth={1.5} color={p.text} />
                          </Pressable>
                        </View>
                      </View>
                    </Card>
                  );
                })
              )}
              <Card style={{ backgroundColor: p.bg, gap: 4 }}>
                <View style={st.between}>
                  <Text style={[v2text.body, { color: p.text, fontSize: 14 }]}>{t("hv.outcome.returned")}</Text>
                  <Text style={[v2text.strong, { color: back > 0n ? p.warn : p.text, fontSize: 14 }]}>{formatTiyinAuto(back)}</Text>
                </View>
                <View style={st.between}>
                  <Text style={[v2text.body, { color: p.text }]}>{t("hv.outcome.pays")}</Text>
                  <Text style={[st.amount, { color: p.text }]}>{formatTiyinAuto(pays)}</Text>
                </View>
                <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.outcome.note")}</Text>
              </Card>
              {anyReturned ? (
                <Card style={{ marginTop: 4 }}>
                  <PaymentV2
                    paymentType={stop.paymentType}
                    debtRequest={stop.debtRequest}
                    value={payValue}
                    plan={plan}
                    onChange={setPay}
                    receipt={receipt}
                    onReceipt={onReceipt}
                    onAskDebt={() => {
                      setError(null);
                      requestDebt(tripId, stop.id, null).then(onReload, (e: unknown) =>
                        setError(e instanceof ApiError && e.problem.status > 0 && e.problem.detail ? e.problem.detail : t("common.saveError")),
                      );
                    }}
                    onRefresh={onReload}
                    busy={busy}
                  />
                </Card>
              ) : null}
            </>
          ) : (
            <>
              <Text style={[v2text.lab, { color: p.text2, marginTop: 4 }]}>{t("sheet.reasonTitle")}</Text>
              <View style={st.chips} accessibilityRole="radiogroup">
                {REASONS.map((r) => {
                  const on = reason === r;
                  return (
                    <Pressable
                      key={r}
                      accessibilityRole="radio"
                      accessibilityState={{ checked: on }}
                      onPress={() => setReason(r)}
                      style={[st.chip, { borderColor: on ? p.danger : p.line, backgroundColor: on ? p.dangerBg : p.card }]}
                    >
                      {on ? <Check size={14} strokeWidth={1.5} color={p.danger} /> : null}
                      <Text style={[st.chipText, { color: on ? p.danger : p.text }]}>{t(`sheet.reasons.${r}` as MessageKey)}</Text>
                    </Pressable>
                  );
                })}
              </View>
              {reason === "other" ? (
                <TextInput
                  accessibilityLabel={t("sheet.otherPlaceholder")}
                  value={other}
                  onChangeText={(v) => setOther(v.slice(0, 300))}
                  placeholder={t("sheet.otherPlaceholder")}
                  placeholderTextColor={p.text2}
                  multiline
                  style={[st.other, { borderColor: p.line, backgroundColor: p.card, color: p.text }]}
                />
              ) : null}
            </>
          )}
          {error ? (
            <Card style={{ backgroundColor: p.dangerBg, borderColor: p.dangerBg }}>
              <Text accessibilityRole="alert" style={[v2text.body, { color: p.danger, fontSize: 14 }]}>
                {error}
              </Text>
            </Card>
          ) : null}
        </ScrollView>
        <View style={[st.footer, { backgroundColor: p.card, borderTopColor: p.line, paddingBottom: insets.bottom + 16 }]}>
          {partialTab ? (
            <Btn
              label={t("sheet.markPartial")}
              loading={busy}
              disabled={!anyReturned || payBlocked || busy}
              onPress={() => void submit()}
              style={{ backgroundColor: p.warn }}
            />
          ) : (
            <Btn label={t("sheet.markUndelivered")} loading={busy} disabled={!reasonText || busy} onPress={() => void submit()} style={{ backgroundColor: p.danger }} />
          )}
        </View>
      </KeyboardAvoidingView>
    </Modal>
  );
}

const st = StyleSheet.create({
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  row: { flexDirection: "row", alignItems: "center", gap: 8 },
  between: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 8 },
  line: { paddingHorizontal: 12, paddingVertical: 10 },
  step: { width: 40, height: 40, borderRadius: 10, borderWidth: 1, alignItems: "center", justifyContent: "center" },
  qty: { width: 44, height: 44, textAlign: "center", fontFamily: font.semibold, fontSize: 17, padding: 0 },
  amount: { fontFamily: font.semibold, fontSize: 17, lineHeight: 22 },
  chips: { flexDirection: "row", flexWrap: "wrap", gap: 6 },
  chip: { flexDirection: "row", alignItems: "center", gap: 4, borderWidth: 1, borderRadius: 999, paddingHorizontal: 14, minHeight: 44 },
  chipText: { fontFamily: font.medium, fontSize: 14 },
  other: { minHeight: 80, borderWidth: 1, borderRadius: 12, padding: 12, fontFamily: font.regular, fontSize: 15, textAlignVertical: "top" },
  footer: { borderTopWidth: 1, paddingHorizontal: 16, paddingTop: 10, gap: 8 },
});
