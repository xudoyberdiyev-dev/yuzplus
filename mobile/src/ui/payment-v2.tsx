import { Pressable, StyleSheet, Text, TextInput, View } from "react-native";
import { Camera, Check, CircleCheck, CircleX, Clock, RefreshCw } from "lucide-react-native";
import { useT, type MessageKey } from "../i18n";
import { formatTiyin } from "../lib/format";
import { cashDigits, groupDigits } from "../lib/stop-view";
import { debtApproval, ONLINE_METHODS, type PayInput, type PayMethod, type PayMode, type PayPlan } from "../lib/pay-view";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { Btn, Chip, Segmented, v2text } from "./v2";

// HV-5 (2-qism): «Toʻlov» v2 (dizayn: 08 Toʻlov). Mantiq — PaymentCard (HD2–HD5) bilan bir xil: rejim × usul, online turi,
// summalar, chek rasmi, naqd buyurtmani toʻliq qarzga — menejer ruxsati. Faqat koʻrinish: ranglar useTheme().p dan.

const MODES: PayMode[] = ["full", "partial", "debt"];
const METHODS: PayMethod[] = ["cash", "online", "mixed"];

export function PaymentV2({
  paymentType,
  debtRequest,
  value,
  plan,
  onChange,
  receipt,
  onReceipt,
  onAskDebt,
  onRefresh,
  busy,
}: {
  paymentType: string;
  debtRequest: string | null | undefined;
  value: PayInput;
  plan: PayPlan;
  onChange: (v: PayInput) => void;
  receipt: boolean;
  onReceipt: () => void;
  onAskDebt: () => void;
  onRefresh: () => void;
  busy: boolean;
}) {
  const { t } = useT();
  const { p } = useTheme();
  const approval = debtApproval(paymentType, value.mode, debtRequest);
  const showCash = value.mode !== "debt" && value.method !== "online" && !(value.mode === "full" && value.method === "cash");
  const showOnline = value.mode === "partial" && value.method !== "cash";
  const needsOnlineKind = value.mode !== "debt" && value.method !== "cash";
  return (
    <View style={{ gap: 8 }}>
      <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.pay.howMuch")}</Text>
      <Segmented value={value.mode} options={MODES.map((m) => ({ value: m, label: t(`pay2.mode.${m}` as MessageKey) }))} onChange={(m) => onChange({ ...value, mode: m })} />
      {value.mode !== "debt" ? (
        <>
          <Text style={[v2text.lab, { color: p.text2, marginTop: 4 }]}>{t("hv.pay.how")}</Text>
          <Segmented
            value={value.method}
            options={METHODS.map((m) => ({ value: m, label: t(`pay2.method.${m}` as MessageKey) }))}
            onChange={(m) => onChange({ ...value, method: m })}
          />
        </>
      ) : null}
      {showCash ? <Amount label={t("pay2.cashAmount")} id="pay-cash" value={value.cash} onChange={(v) => onChange({ ...value, cash: v })} error={plan.error === "over"} /> : null}
      {showOnline ? (
        <Amount label={t("pay2.onlineAmount")} id="pay-online" value={value.online} onChange={(v) => onChange({ ...value, online: v })} error={plan.error === "over"} />
      ) : null}
      {needsOnlineKind ? (
        <View style={st.pills} accessibilityRole="radiogroup">
          {ONLINE_METHODS.map((k) => {
            const on = value.onlineMethod === k;
            return (
              <Pressable
                key={k}
                accessibilityRole="radio"
                accessibilityState={{ checked: on }}
                onPress={() => onChange({ ...value, onlineMethod: k })}
                style={[st.pill, { borderColor: on ? p.accent : p.line, backgroundColor: on ? p.soft : p.card }]}
              >
                {on ? <Check size={14} strokeWidth={1.5} color={p.softText} /> : null}
                <Text style={[st.pillText, { color: on ? p.softText : p.text }]}>{t(`pay2.online.${k}` as MessageKey)}</Text>
              </Pressable>
            );
          })}
        </View>
      ) : null}
      {plan.online > 0n ? (
        <Pressable
          accessibilityRole="button"
          accessibilityState={{ disabled: busy }}
          onPress={onReceipt}
          disabled={busy}
          style={(s) => [st.receipt, { borderColor: receipt ? p.ok : p.accent }, (s.pressed || busy) && { opacity: 0.6 }]}
        >
          {receipt ? <CircleCheck size={18} strokeWidth={1.5} color={p.ok} /> : <Camera size={18} strokeWidth={1.5} color={p.softText} />}
          <Text style={[st.receiptText, { color: receipt ? p.ok : p.softText }]}>{receipt ? t("pay2.receiptDone") : t("pay2.receipt")}</Text>
        </Pressable>
      ) : null}
      <View style={[st.sum, { backgroundColor: p.bg, borderColor: p.line }]}>
        <Line label={t("pay2.cash")} value={formatTiyin(plan.cash, true)} />
        <Line label={t("pay2.onlineWait")} value={formatTiyin(plan.online, true)} />
        <Line label={t("pay2.debt")} value={formatTiyin(plan.debt, true)} warn={plan.debt > 0n} />
      </View>
      {plan.error ? (
        <Text accessibilityRole="alert" style={[v2text.body, { color: p.danger, fontSize: 14 }]}>
          {t(`pay2.error.${plan.error}` as MessageKey)}
        </Text>
      ) : null}
      {plan.online > 0n ? <Text style={[v2text.lab, { color: p.text2 }]}>{t("pay2.onlineHint")}</Text> : null}
      {approval === "ask" || approval === "rejected" ? (
        <View style={{ gap: 8 }}>
          {approval === "rejected" ? <Chip tone="danger" icon={CircleX} label={t("pay2.debtRejected")} /> : null}
          <Text style={[v2text.lab, { color: p.text2 }]}>{t("pay2.debtNeedsApproval")}</Text>
          <Btn label={t("pay2.askDebt")} variant="secondary" disabled={busy} onPress={onAskDebt} />
        </View>
      ) : null}
      {approval === "pending" ? (
        <View style={[st.row, { gap: 8 }]}>
          <Chip tone="warn" icon={Clock} label={t("pay2.debtPending")} />
          <Pressable accessibilityRole="button" accessibilityLabel={t("pay2.refresh")} onPress={onRefresh} hitSlop={8} style={st.refresh}>
            <RefreshCw size={18} strokeWidth={1.5} color={p.text2} />
          </Pressable>
        </View>
      ) : null}
      {approval === "approved" ? <Chip tone="ok" icon={CircleCheck} label={t("pay2.debtApproved")} /> : null}
    </View>
  );
}

function Amount({ label, id, value, onChange, error }: { label: string; id: string; value: string; onChange: (v: string) => void; error: boolean }) {
  const { t } = useT();
  const { p } = useTheme();
  return (
    <View style={{ gap: 6, marginTop: 4 }}>
      <Text style={[v2text.lab, { color: p.text2 }]} nativeID={id}>
        {label}
      </Text>
      <View style={[st.field, { borderColor: error ? p.danger : p.accent, backgroundColor: p.card }]}>
        <TextInput
          accessibilityLabelledBy={id}
          accessibilityLabel={label}
          value={groupDigits(value)}
          onChangeText={(v) => onChange(cashDigits(v))}
          keyboardType="number-pad"
          style={[st.input, { color: p.text }]}
        />
        <Text style={[v2text.lab, { color: p.text2, fontSize: 13 }]}>{t("hv.pay.som")}</Text>
      </View>
    </View>
  );
}

function Line({ label, value, warn }: { label: string; value: string; warn?: boolean }) {
  const { p } = useTheme();
  return (
    <View style={st.between}>
      <Text style={[v2text.body, { color: p.text, fontSize: 14 }]}>{label}</Text>
      <Text style={[v2text.strong, { color: warn ? p.warn : p.text, fontSize: 14 }]}>{value}</Text>
    </View>
  );
}

const st = StyleSheet.create({
  row: { flexDirection: "row", alignItems: "center" },
  between: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 8 },
  pills: { flexDirection: "row", flexWrap: "wrap", gap: 6 },
  pill: { flexDirection: "row", alignItems: "center", gap: 4, borderWidth: 1, borderRadius: 999, paddingHorizontal: 14, minHeight: 40 },
  pillText: { fontFamily: font.medium, fontSize: 14 },
  receipt: { flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 8, minHeight: 48, borderRadius: 12, borderWidth: 1.5, borderStyle: "dashed", paddingHorizontal: 12 },
  receiptText: { fontFamily: font.semibold, fontSize: 14 },
  sum: { borderWidth: 1, borderRadius: 14, paddingHorizontal: 14, paddingVertical: 12, gap: 6 },
  field: { flexDirection: "row", alignItems: "center", gap: 8, height: 56, borderWidth: 1, borderRadius: 12, paddingHorizontal: 14 },
  input: { flex: 1, fontFamily: font.semibold, fontSize: 22 },
  refresh: { width: 44, height: 44, alignItems: "center", justifyContent: "center" },
});
