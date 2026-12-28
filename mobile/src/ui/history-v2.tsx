import { RefreshControl, ScrollView, StyleSheet, Text, View } from "react-native";
import { router } from "expo-router";
import { CircleCheck, CircleX, Clock } from "lucide-react-native";
import { useT, type MessageKey } from "../i18n";
import { formatDayMonth, formatTiyinAuto, toTiyin } from "../lib/format";
import { monthLabel, thisMonth } from "../lib/expense-core";
import { myHistory } from "../lib/trips";
import { dateWeekday, historyCounts, monthStats, type TripSummary } from "../lib/trip-view";
import { useAsync } from "../lib/use-async";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { StateError, StateLoading } from "./states-v2";
import { Card, Chip, Header, v2text } from "./v2";

// HV-7 (3-qism): «Reyslar tarixi» v2 (dizayn: 14 Tarix). Maʼlumot eski ekran bilan bir xil (myHistory — oxirgi 100 ta reys).
// Dizayndagi boshlanish–tugash vaqti va «qisman» soni API’da yoʻq — qoʻyilmadi; «Topshirildi» oʻrnida — reyslar summasi.

export function HistoryV2() {
  const { t, locale } = useT();
  const { p } = useTheme();
  const history = useAsync(myHistory);
  const month = thisMonth();
  const items = history.data ?? [];
  const ready = history.data !== undefined;
  const stats = monthStats(items, month);
  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      {/* HV-2: v2 da «Yana» ichidan ochiladi — orqaga «Yana»ga */}
      <Header title={t("history.title")} back={() => router.navigate("/more")} />
      <ScrollView
        contentContainerStyle={st.body}
        refreshControl={<RefreshControl refreshing={history.loading && ready} onRefresh={() => void history.reload()} tintColor={p.accent} />}
      >
        {history.loading && !ready ? (
          <StateLoading label={t("hv.history.loading")} />
        ) : null}
        {history.error && !ready ? (
          <StateError retry={() => void history.reload()} />
        ) : null}
        {ready ? (
          <>
            <Text style={[v2text.section, { color: p.text2 }]}>{t("hv.history.monthHint", { month: monthLabel(month, locale) })}</Text>
            <View style={st.stats}>
              <Kpi label={t("hv.home.weekTrips")} value={String(stats.trips)} />
              <Kpi label={t("hv.home.weekStops")} value={String(stats.stops)} />
              <Kpi label={t("hv.history.sum")} value={formatTiyinAuto(stats.total)} small />
            </View>
            {items.length === 0 ? (
              <Text style={[v2text.body, { color: p.text2, textAlign: "center", padding: 16 }]}>{t("history.empty")}</Text>
            ) : (
              items.map((s) => <TripRow key={s.id} s={s} />)
            )}
          </>
        ) : null}
      </ScrollView>
    </View>
  );
}

function Kpi({ label, value, small }: { label: string; value: string; small?: boolean }) {
  const { p } = useTheme();
  return (
    <Card style={st.kpi}>
      <Text style={[v2text.lab, { color: p.text2 }]}>{label}</Text>
      <Text style={[small ? st.kpiSmall : st.kpiBig, { color: p.text }]} numberOfLines={1} adjustsFontSizeToFit>
        {value}
      </Text>
    </Card>
  );
}

/** Reys qatori (dizayn: sana + holat / raqam / manzillar va summa). */
function TripRow({ s }: { s: TripSummary }) {
  const { t } = useT();
  const { p } = useTheme();
  const c = historyCounts(s);
  const counts = `${t("hv.history.row", { stops: c.stops, delivered: c.delivered })}${c.failed > 0 ? ` · ${t("hv.history.failed", { count: c.failed })}` : ""}`;
  const label = t(`status.${s.status}` as MessageKey);
  return (
    <Card>
      <View style={st.between}>
        <Text style={[st.date, { color: p.text }]}>{`${t(`weekday.${dateWeekday(s.tripDate)}` as MessageKey)}, ${formatDayMonth(s.tripDate)}`}</Text>
        {s.status === "DONE" ? (
          <Chip tone="ok" icon={CircleCheck} label={label} />
        ) : s.status === "CANCELLED" ? (
          <Chip tone="danger" icon={CircleX} label={label} />
        ) : (
          <Chip tone="warn" icon={Clock} label={label} />
        )}
      </View>
      <Text style={[v2text.lab, { color: p.text2, marginTop: 2 }]}>{s.number}</Text>
      <View style={[st.between, { marginTop: 8 }]}>
        <Text
          style={[v2text.lab, { color: p.text2, flex: 1 }]}
          accessibilityLabel={t("hv.history.rowA11y", { stops: c.stops, delivered: c.delivered, failed: c.failed })}
        >
          {counts}
        </Text>
        <Text style={[v2text.strong, { color: p.text }]}>{formatTiyinAuto(toTiyin(s.total))}</Text>
      </View>
    </Card>
  );
}

const st = StyleSheet.create({
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  stats: { flexDirection: "row", gap: 8 },
  kpi: { flex: 1, paddingHorizontal: 12, paddingVertical: 10 },
  kpiBig: { fontFamily: font.semibold, fontSize: 18, lineHeight: 24 },
  kpiSmall: { fontFamily: font.semibold, fontSize: 15, lineHeight: 24 },
  between: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 8 },
  date: { fontFamily: font.semibold, fontSize: 14, lineHeight: 19, flexShrink: 1 },
});
