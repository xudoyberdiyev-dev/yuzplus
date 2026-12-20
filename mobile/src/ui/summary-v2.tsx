import { ScrollView, StyleSheet, Text, View } from "react-native";
import { Banknote, CircleCheck, Clock, Package, Wallet } from "lucide-react-native";
import { router } from "expo-router";
import { useT } from "../i18n";
import { formatTiyinAuto, toTiyin } from "../lib/format";
import { cashInHand, outcomeCounts, paymentTotals, stops, type TripDetail } from "../lib/trip-view";
import { useTheme } from "./theme-context";
import { Btn, Card, Chip, Header, v2text } from "./v2";

// HV-7 (1-qism): «Reys yakuni» v2 (dizayn: 10 Yakun). Mantiq eski TripSummary bilan AYNAN bir xil — faqat koʻrinish v2.

/** «Reys yakunlandi»: natijalar, Kassirga topshiriladigan naqd, omborga qaytadigan tovar, holat. */
export function TripSummaryV2({ trip, onHome }: { trip: TripDetail; onHome: () => void }) {
  const { t } = useT();
  const { p } = useTheme();
  const c = outcomeCounts(trip);
  const taken = cashInHand(trip);
  const pay = paymentTotals(trip);
  const back = stops(trip).filter((s) => s.outcome === "PARTIAL" || s.outcome === "UNDELIVERED");
  const done = trip.status === "DONE";
  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <Header title={t("finish.title")} sub={trip.number} />
      <ScrollView contentContainerStyle={st.body}>
        <View style={st.counts}>
          <Count value={c.delivered} label={t("route.delivered")} color={p.ok} />
          <Count value={c.partial} label={t("stop.partial")} color={p.warn} />
          <Count value={c.undelivered} label={t("route.undelivered")} color={p.danger} />
        </View>

        <Card style={st.cardGap}>
          <View style={st.titleRow}>
            <Banknote size={18} strokeWidth={1.5} color={p.text} />
            <Text style={[v2text.strong, { color: p.text }]}>{t("finish.cashTitle")}</Text>
          </View>
          <Row label={t("finish.taken")} value={formatTiyinAuto(pay.cash)} />
          {pay.onlinePending > 0n ? <Row label={t("finish.onlinePending")} value={formatTiyinAuto(pay.onlinePending)} tone={p.warn} /> : null}
          {pay.onlineConfirmed > 0n ? <Row label={t("finish.onlineConfirmed")} value={formatTiyinAuto(pay.onlineConfirmed)} /> : null}
          <Row label={t("finish.debt")} value={formatTiyinAuto(pay.debt)} tone={pay.debt > 0n ? p.warn : undefined} />
          <View style={[st.between, st.total, { borderTopColor: p.line }]}>
            <Text style={[v2text.strong, { color: p.text }]}>{t("finish.handover")}</Text>
            <Text style={[st.totalValue, { color: p.softText }]}>{formatTiyinAuto(taken)}</Text>
          </View>
        </Card>

        <Card style={st.cardGap}>
          <View style={st.titleRow}>
            <Package size={18} strokeWidth={1.5} color={p.text} />
            <Text style={[v2text.strong, { color: p.text }]}>{t("finish.returnTitle")}</Text>
          </View>
          {back.length === 0 ? (
            <Text style={[v2text.body, { color: p.text2, fontSize: 14 }]}>{t("finish.noReturn")}</Text>
          ) : (
            back.map((s) => (
              <View key={s.id} style={st.between}>
                <View style={{ flex: 1 }}>
                  <Text style={[v2text.body, { color: p.text, fontSize: 14 }]}>
                    {s.outcome === "PARTIAL" ? t("hv.summary.returnPartial", { customer: s.customer }) : t("hv.summary.returnWhole", { customer: s.customer })}
                  </Text>
                  {s.outcome === "PARTIAL" && s.returnNumber ? <Text style={[v2text.lab, { color: p.text2 }]}>{s.returnNumber}</Text> : null}
                </View>
                {s.outcome === "PARTIAL" ? (
                  s.returnTotal ? <Text style={[v2text.strong, { color: p.text, fontSize: 14 }]}>{formatTiyinAuto(toTiyin(s.returnTotal))}</Text> : null
                ) : (
                  <Text style={[v2text.lab, { color: p.text2, fontSize: 14 }]}>{t("hv.route.boxes", { count: s.places })}</Text>
                )}
              </View>
            ))
          )}
        </Card>

        <Card style={st.cardGap}>
          <View style={st.between}>
            <Text style={[v2text.body, { color: p.text2, flex: 1, fontSize: 14 }]}>{t(done ? "finish.acceptedText" : "finish.waitingText")}</Text>
            {done ? <Chip tone="ok" icon={CircleCheck} label={t("finish.accepted")} /> : <Chip tone="warn" icon={Clock} label={t("finish.waiting")} />}
          </View>
        </Card>
      </ScrollView>
      <View style={[st.footer, { backgroundColor: p.card, borderTopColor: p.line, paddingBottom: 12 }]}>
        {trip.status === "RETURN_WAIT" ? (
          <Btn label={t("exp.title")} icon={Wallet} variant="secondary" onPress={() => router.push(`/expenses?trip=${trip.id}`)} />
        ) : null}
        <Btn label={t("finish.home")} onPress={onHome} />
      </View>
    </View>
  );
}

function Count({ value, label, color }: { value: number; label: string; color: string }) {
  const { p } = useTheme();
  return (
    <View accessible accessibilityLabel={`${value} ${label}`} style={{ flex: 1 }}>
      <Card style={[st.count, { flex: 1 }]}>
        <Text style={[st.big, { color }]}>{value}</Text>
        <Text style={[v2text.lab, { color: p.text2 }]} numberOfLines={2}>
          {label}
        </Text>
      </Card>
    </View>
  );
}

function Row({ label, value, tone }: { label: string; value: string; tone?: string }) {
  const { p } = useTheme();
  return (
    <View style={st.between}>
      <Text style={[v2text.body, { color: p.text2, fontSize: 14, flexShrink: 1 }]}>{label}</Text>
      <Text style={[v2text.body, { color: tone ?? p.text, fontSize: 14 }]}>{value}</Text>
    </View>
  );
}

const st = StyleSheet.create({
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  counts: { flexDirection: "row", gap: 8 },
  count: { flex: 1, alignItems: "center", paddingHorizontal: 10, paddingVertical: 10 },
  big: { fontFamily: v2text.section.fontFamily, fontSize: 18, lineHeight: 24 },
  cardGap: { gap: 7 },
  titleRow: { flexDirection: "row", alignItems: "center", gap: 10 },
  between: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 8 },
  total: { borderTopWidth: 1, borderStyle: "dashed", paddingTop: 8 },
  totalValue: { fontFamily: v2text.section.fontFamily, fontSize: 20, lineHeight: 26 },
  footer: { borderTopWidth: 1, paddingHorizontal: 16, paddingTop: 12, gap: 8 },
});
