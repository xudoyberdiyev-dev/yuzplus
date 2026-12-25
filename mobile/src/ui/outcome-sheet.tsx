import { useState } from "react";
import { KeyboardAvoidingView, Modal, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { useT, type MessageKey } from "../i18n";
import { ApiError } from "../lib/api";
import { formatMoney, formatTiyin, toTiyin } from "../lib/format";
import { returnedAmount } from "../lib/stop-view";
import { sendOutcome } from "../lib/queue";
import { SessionGoneError } from "../lib/owned-list";
import { recordPoint } from "../lib/location";
import { formatQty, parseQty, qtyInputText } from "../lib/qty";
import { partial, requestDebt, stopLinesScaled, undeliver } from "../lib/trips";
import { debtApproval, defaultPay, planPayment, type PayInput } from "../lib/pay-view";
import { PaymentCard } from "./payment-card";
import type { TripStop } from "../lib/trip-view";
import { useAsync } from "../lib/use-async";
import { Card, ErrorState, Loading, Notice } from "./blocks";
import { Button } from "./parts";
import { color, font, radius, space, text } from "./theme";

const REASONS = ["closed", "noMoney", "notOrdered", "noAddress", "other"] as const;
type Reason = (typeof REASONS)[number];

/** «Qisman yetkazish yoki yetkazilmadi» pastki oynasi (dizayn «Qisman»). */
export function OutcomeSheet({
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
  const insets = useSafeAreaInsets();
  const [tab, setTab] = useState(initialTab);
  // KS5-5: qatorlar aniqlik bilan (kg/l — «1,5»); kasr maydonida yozilayotgan matn alohida saqlanadi
  const lines = useAsync(() => stopLinesScaled(tripId, stop.id));
  const [typed, setTyped] = useState<Record<number, string | undefined>>({});
  const [returned, setReturned] = useState<Record<number, number>>({});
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

  return (
    <Modal transparent animationType="slide" onRequestClose={onClose} statusBarTranslucent>
      <Pressable accessibilityRole="button" accessibilityLabel={t("sheet.close")} style={styles.backdrop} onPress={onClose} />
      <KeyboardAvoidingView behavior={Platform.OS === "ios" ? "padding" : undefined} style={[styles.sheet, { paddingBottom: insets.bottom + 16 }]}>
        <View style={styles.grip} />
        <Text style={[text.title, { marginBottom: space.md }]}>{stop.customer}</Text>
        <View style={styles.tabs} accessibilityRole="tablist">
          {(["partial", "undelivered"] as const).map((k) => {
            const on = tab === k;
            return (
              <Pressable key={k} accessibilityRole="tab" accessibilityState={{ selected: on }} onPress={() => setTab(k)} style={[styles.tab, on && styles.tabOn]}>
                <Text style={[styles.tabText, on && { color: k === "partial" ? color.warning : color.danger }]}>
                  {t(k === "partial" ? "sheet.partialTab" : "sheet.undeliveredTab")}
                </Text>
              </Pressable>
            );
          })}
        </View>
        <ScrollView style={{ maxHeight: 520 }} contentContainerStyle={{ gap: space.md, paddingVertical: space.md }} keyboardShouldPersistTaps="handled">
          {tab === "partial" ? (
            <>
              <Text style={[text.body, { color: color.textSecondary, fontSize: 14 }]}>{t("sheet.partialIntro")}</Text>
              {lines.loading && !lines.data ? (
                <Loading />
              ) : lines.error && !lines.data ? (
                <ErrorState message={t("common.loadError")} retry={() => void lines.reload()} retryLabel={t("common.retry")} />
              ) : (
                <Card style={{ paddingVertical: 4, gap: 0 }}>
                  {(lines.data ?? []).map((l, i) => (
                    <View key={l.id} style={[styles.line, i > 0 && { borderTopWidth: 1, borderTopColor: color.divider }]}>
                      <View style={{ flex: 1 }}>
                        <Text style={text.bodyStrong}>{l.product}</Text>
                        <Text style={[text.caption, { fontSize: 13 }]}>{l.scale > 0
                            ? t("sheet.lineFrac", { qty: formatQty(l.qty, l.scale), unit: l.unit ?? "", price: formatMoney(l.price) })
                            : t("sheet.line", { qty: l.qty, price: formatMoney(l.price) })}</Text>
                      </View>
                      <View style={{ alignItems: "flex-end", gap: 4 }}>
                        <Text style={text.caption} nativeID={`ret-${l.id}`}>
                          {t("sheet.returned")}
                        </Text>
                        <TextInput
                          accessibilityLabelledBy={`ret-${l.id}`}
                          value={qtyInputText(returned[l.id] ?? 0, l.scale, typed[l.id])}
                          onChangeText={(v) => {
                            setTyped({ ...typed, [l.id]: v });
                            setReturned({ ...returned, [l.id]: parseQty(v, l.scale, l.qty) });
                          }}
                          keyboardType={l.scale > 0 ? "decimal-pad" : "number-pad"}
                          selectTextOnFocus
                          style={styles.qty}
                        />
                      </View>
                    </View>
                  ))}
                </Card>
              )}
              <Card>
                <View style={styles.spread}>
                  <Text style={text.caption}>{t("sheet.returned")}</Text>
                  <Text style={[text.bodyStrong, { color: color.warning }]}>{formatTiyin(back)}</Text>
                </View>
                <View style={styles.spread}>
                  <Text style={text.caption}>{t("sheet.customerPays")}</Text>
                  <Text style={[text.bodyStrong, { fontSize: 18 }]}>{formatTiyin(pays)}</Text>
                </View>
                <Text style={[text.caption, { fontSize: 11 }]}>{t("sheet.estimate")}</Text>
              </Card>
              {anyReturned ? (
                <PaymentCard
                  due={pays > 0n ? pays : 0n}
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
              ) : null}
            </>
          ) : (
            <>
              <Text style={text.label}>{t("sheet.reasonTitle")}</Text>
              <View style={{ flexDirection: "row", flexWrap: "wrap", gap: space.sm }}>
                {REASONS.map((r) => {
                  const on = reason === r;
                  return (
                    <Pressable
                      key={r}
                      accessibilityRole="radio"
                      accessibilityState={{ checked: on }}
                      onPress={() => setReason(r)}
                      style={[styles.reason, on && { borderColor: color.danger, backgroundColor: color.dangerBg }]}
                    >
                      <Text style={[styles.reasonText, on && { color: color.danger }]}>{t(`sheet.reasons.${r}` as MessageKey)}</Text>
                    </Pressable>
                  );
                })}
              </View>
              {reason === "other" ? (
                <TextInput
                  value={other}
                  onChangeText={(v) => setOther(v.slice(0, 300))}
                  placeholder={t("sheet.otherPlaceholder")}
                  placeholderTextColor={color.textDisabled}
                  multiline
                  style={styles.other}
                />
              ) : null}
            </>
          )}
          {error ? <Notice>{error}</Notice> : null}
        </ScrollView>
        {tab === "partial" ? (
          <Button label={t("sheet.markPartial")} loading={busy} disabled={!anyReturned || payBlocked || busy} onPress={() => void submit()} />
        ) : (
          <Button label={t("sheet.markUndelivered")} loading={busy} disabled={!reasonText || busy} onPress={() => void submit()} />
        )}
      </KeyboardAvoidingView>
    </Modal>
  );
}

const styles = StyleSheet.create({
  backdrop: { flex: 1, backgroundColor: color.overlay },
  sheet: { backgroundColor: color.background, borderTopLeftRadius: radius.sheet, borderTopRightRadius: radius.sheet, paddingHorizontal: space.lg, paddingTop: 10 },
  grip: { alignSelf: "center", width: 40, height: 4, borderRadius: 2, backgroundColor: color.borderStrong, marginBottom: 14 },
  tabs: { flexDirection: "row", backgroundColor: color.divider, borderRadius: radius.control, padding: 4 },
  tab: { flex: 1, height: 40, borderRadius: 8, alignItems: "center", justifyContent: "center" },
  tabOn: { backgroundColor: color.surface },
  tabText: { fontFamily: font.semibold, fontSize: 15, color: color.textSecondary },
  line: { flexDirection: "row", alignItems: "center", gap: 12, paddingVertical: 12 },
  qty: {
    width: 76,
    height: 40,
    borderWidth: 1,
    borderColor: color.border,
    borderRadius: radius.control,
    textAlign: "right",
    paddingHorizontal: 10,
    fontFamily: font.semibold,
    fontSize: 17,
    color: color.textPrimary,
    backgroundColor: color.surface,
  },
  spread: { flexDirection: "row", justifyContent: "space-between", alignItems: "center" },
  reason: { borderWidth: 1, borderColor: color.border, borderRadius: radius.pill, paddingHorizontal: 14, minHeight: 40, justifyContent: "center", backgroundColor: color.surface },
  reasonText: { fontFamily: font.medium, fontSize: 14, color: color.textPrimary },
  other: {
    minHeight: 80,
    borderWidth: 1,
    borderColor: color.border,
    borderRadius: radius.control,
    padding: 12,
    fontFamily: font.regular,
    fontSize: 15,
    color: color.textPrimary,
    backgroundColor: color.surface,
    textAlignVertical: "top",
  },
});
