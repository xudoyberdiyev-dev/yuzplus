import { Pressable, StyleSheet, Text, TextInput, View } from "react-native";
import { Banknote, Camera, Check, RefreshCw } from "lucide-react-native";
import { useT, type MessageKey } from "../i18n";
import { formatTiyin } from "../lib/format";
import { cashDigits, groupDigits } from "../lib/stop-view";
import { debtApproval, ONLINE_METHODS, type PayInput, type PayMethod, type PayMode, type PayPlan } from "../lib/pay-view";
import { Card, Chip, StatusIcons } from "./blocks";
import { Button } from "./parts";
import { color, font, radius, space, text } from "./theme";

const MODES: PayMode[] = ["full", "partial", "debt"];
const METHODS: PayMethod[] = ["cash", "online", "mixed"];

/**
 * HD2–HD5: bekatda toʻlov — «Toʻliq toʻlov» / «Qisman toʻlov» / «Toʻliq qarzga», usul naqd / online / aralash. Qolgan summa mijoz
 * qarziga; online — Kassir tasdigʻini kutadi (chek rasmi tavsiya); naqd buyurtma toʻliq qarzga — menejer ruxsati.
 */
export function PaymentCard({
  due,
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
  due: bigint;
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
  const approval = debtApproval(paymentType, value.mode, debtRequest);
  const showCash = value.mode !== "debt" && value.method !== "online" && !(value.mode === "full" && value.method === "cash");
  const showOnline = value.mode === "partial" && value.method !== "cash";
  const needsOnlineKind = value.mode !== "debt" && value.method !== "cash";
  return (
    <Card accent="active">
      <View style={styles.spread}>
        <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
          <Banknote size={20} strokeWidth={1.5} color={color.primaryButton} />
          <Text style={text.bodyStrong}>{t("pay2.title")}</Text>
        </View>
        <Text style={[text.caption, { fontSize: 13 }]}>{t("stop.cashDue", { amount: formatTiyin(due) })}</Text>
      </View>
      <Segment
        items={MODES.map((m) => ({
          key: m,
          label: t(`pay2.mode.${m}` as MessageKey),
        }))}
        value={value.mode}
        onPress={(m) => onChange({ ...value, mode: m as PayMode })}
      />
      {value.mode !== "debt" ? (
        <Segment
          items={METHODS.map((m) => ({
            key: m,
            label: t(`pay2.method.${m}` as MessageKey),
          }))}
          value={value.method}
          onPress={(m) => onChange({ ...value, method: m as PayMethod })}
        />
      ) : null}
      {needsOnlineKind ? (
        <View style={{ flexDirection: "row", flexWrap: "wrap", gap: space.sm }} accessibilityRole="radiogroup">
          {ONLINE_METHODS.map((k) => {
            const on = value.onlineMethod === k;
            return (
              <Pressable
                key={k}
                accessibilityRole="radio"
                accessibilityState={{ checked: on }}
                onPress={() => onChange({ ...value, onlineMethod: k })}
                style={[styles.pill, on && styles.pillOn]}
              >
                <Text style={[styles.pillText, on && { color: color.primaryButton }]}>{t(`pay2.online.${k}` as MessageKey)}</Text>
              </Pressable>
            );
          })}
        </View>
      ) : null}
      {showCash ? (
        <Amount
          label={t("pay2.cashAmount")}
          id="pay-cash"
          value={value.cash}
          onChange={(v) => onChange({ ...value, cash: v })}
          error={plan.error === "over"}
        />
      ) : null}
      {showOnline ? (
        <Amount
          label={t("pay2.onlineAmount")}
          id="pay-online"
          value={value.online}
          onChange={(v) => onChange({ ...value, online: v })}
          error={plan.error === "over"}
        />
      ) : null}
      {value.mode !== "debt" ? (
        <View style={{ gap: 4 }}>
          {plan.cash > 0n ? <Line label={t("pay2.cash")} value={formatTiyin(plan.cash)} /> : null}
          {plan.online > 0n ? <Line label={t("pay2.onlineWait")} value={formatTiyin(plan.online)} /> : null}
          {plan.debt > 0n ? <Line label={t("pay2.debt")} value={formatTiyin(plan.debt)} warn /> : null}
        </View>
      ) : (
        <Line label={t("pay2.debt")} value={formatTiyin(due)} warn />
      )}
      {plan.error ? (
        <Text style={[text.caption, { color: color.danger, fontSize: 13 }]}>{t(`pay2.error.${plan.error}` as MessageKey)}</Text>
      ) : null}
      {plan.online > 0n ? (
        <Pressable accessibilityRole="button" onPress={onReceipt} disabled={busy} style={styles.receipt}>
          {receipt ? (
            <Check size={18} strokeWidth={2} color={color.success} />
          ) : (
            <Camera size={18} strokeWidth={1.5} color={color.textSecondary} />
          )}
          <Text style={[text.body, { flex: 1, fontSize: 14 }]}>{receipt ? t("pay2.receiptDone") : t("pay2.receipt")}</Text>
        </Pressable>
      ) : null}
      {plan.online > 0n ? <Text style={[text.caption, { fontSize: 12 }]}>{t("pay2.onlineHint")}</Text> : null}
      {approval === "ask" || approval === "rejected" ? (
        <View style={{ gap: space.sm }}>
          {approval === "rejected" ? <Chip label={t("pay2.debtRejected")} tone="danger" icon={StatusIcons.warn} /> : null}
          <Text style={[text.caption, { fontSize: 13 }]}>{t("pay2.debtNeedsApproval")}</Text>
          <Button label={t("pay2.askDebt")} variant="secondary" disabled={busy} onPress={onAskDebt} />
        </View>
      ) : null}
      {approval === "pending" ? (
        <View style={{ flexDirection: "row", alignItems: "center", gap: space.sm }}>
          <Chip label={t("pay2.debtPending")} tone="warning" icon={StatusIcons.waiting} />
          <Pressable accessibilityRole="button" accessibilityLabel={t("pay2.refresh")} onPress={onRefresh} hitSlop={10}>
            <RefreshCw size={18} strokeWidth={1.5} color={color.textSecondary} />
          </Pressable>
        </View>
      ) : null}
      {approval === "approved" ? <Chip label={t("pay2.debtApproved")} tone="success" icon={StatusIcons.done} /> : null}
    </Card>
  );
}

function Segment({ items, value, onPress }: { items: { key: string; label: string }[]; value: string; onPress: (k: string) => void }) {
  return (
    <View style={styles.tabs} accessibilityRole="tablist">
      {items.map((i) => {
        const on = i.key === value;
        return (
          <Pressable
            key={i.key}
            accessibilityRole="tab"
            accessibilityState={{ selected: on }}
            onPress={() => onPress(i.key)}
            style={[styles.tab, on && styles.tabOn]}
          >
            <Text style={[styles.tabText, on && { color: color.textPrimary }]} numberOfLines={1}>
              {i.label}
            </Text>
          </Pressable>
        );
      })}
    </View>
  );
}

function Amount({
  label,
  id,
  value,
  onChange,
  error,
}: {
  label: string;
  id: string;
  value: string;
  onChange: (v: string) => void;
  error: boolean;
}) {
  return (
    <View style={{ gap: 4 }}>
      <Text style={text.label} nativeID={id}>
        {label}
      </Text>
      <TextInput
        accessibilityLabelledBy={id}
        value={groupDigits(value)}
        onChangeText={(v) => onChange(cashDigits(v))}
        keyboardType="number-pad"
        style={[styles.amount, error && { borderColor: color.danger }]}
      />
    </View>
  );
}

function Line({ label, value, warn }: { label: string; value: string; warn?: boolean }) {
  return (
    <View style={styles.spread}>
      <Text style={[text.caption, { fontSize: 13 }]}>{label}</Text>
      <Text style={[text.bodyStrong, warn ? { color: color.warning } : null]}>{value}</Text>
    </View>
  );
}

const styles = StyleSheet.create({
  spread: {
    flexDirection: "row",
    justifyContent: "space-between",
    alignItems: "center",
    gap: 8,
  },
  tabs: {
    flexDirection: "row",
    backgroundColor: color.divider,
    borderRadius: radius.control,
    padding: 4,
  },
  tab: {
    flex: 1,
    height: 38,
    borderRadius: 8,
    alignItems: "center",
    justifyContent: "center",
    paddingHorizontal: 4,
  },
  tabOn: { backgroundColor: color.surface },
  tabText: {
    fontFamily: font.semibold,
    fontSize: 13,
    color: color.textSecondary,
  },
  pill: {
    borderWidth: 1,
    borderColor: color.border,
    borderRadius: radius.pill,
    paddingHorizontal: 14,
    minHeight: 36,
    justifyContent: "center",
    backgroundColor: color.surface,
  },
  pillOn: { borderColor: color.primaryButton },
  pillText: { fontFamily: font.medium, fontSize: 14, color: color.textPrimary },
  amount: {
    height: 52,
    borderWidth: 1,
    borderColor: color.primary,
    borderRadius: radius.control,
    paddingHorizontal: 14,
    textAlign: "right",
    fontFamily: font.bold,
    fontSize: 22,
    color: color.textPrimary,
    backgroundColor: color.surface,
  },
  receipt: {
    flexDirection: "row",
    alignItems: "center",
    gap: 10,
    borderWidth: 1,
    borderColor: color.border,
    borderRadius: radius.control,
    padding: 12,
  },
});
