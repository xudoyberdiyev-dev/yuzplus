import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import { ActivityIndicator, Pressable, RefreshControl, ScrollView, StyleSheet, Text, View } from "react-native";
import { router, useFocusEffect } from "expo-router";
import { ChevronLeft, ChevronRight, Plus } from "lucide-react-native";
import { useT } from "../i18n";
import { formatTiyinAuto, toTiyin } from "../lib/format";
import { monthLabel, shiftMonth, thisMonth } from "../lib/expense-core";
import { loadTrip } from "../lib/trip-source";
import { myExpenses } from "../lib/trips";
import { useAsync } from "../lib/use-async";
import { useQueueInfo } from "../lib/use-queue";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { ExpenseRow, ExpensesV2, Info, Pill } from "./expenses-v2";
import { Btn, Card, Header, v2text } from "./v2";

// HV-7 (3-qism): pastki menyudagi «Xarajat» v2 (dizayn: 11 Xarajat). Faol reys boʻlsa — shu reysning «Yoʻl xarajatlari»
// (ExpensesV2, tab rejimida); eski «Xarajatlar» (oy boʻyicha, reyssiz ham) yoʻqolmasin — «Oy boʻyicha» tanlovi orqali.

type View2 = "trip" | "month";

export function SpendV2() {
  const { p } = useTheme();
  const { t } = useT();
  const active = useAsync(loadTrip);
  const [view, setView] = useState<View2>("trip");
  const reload = active.reload;
  // Ekranga qaytilganda reys yangilansin (boshlangan/yakunlangan boʻlishi mumkin); birinchi fokusda — useAsync oʻzi yuklaydi
  const firstFocus = useRef(true);
  useFocusEffect(
    useCallback(() => {
      if (firstFocus.current) {
        firstFocus.current = false;
        return;
      }
      void reload();
    }, [reload]),
  );
  if (active.loading && active.data === undefined && !active.error)
    return (
      <View style={[st.center, { backgroundColor: p.bg }]}>
        <ActivityIndicator color={p.accent} accessibilityLabel={t("hv.exp.loading")} />
      </View>
    );
  // Reysni olishda xato — oy roʻyxati baribir koʻrsatiladi (oʻzining yuklanish/xato holati bor)
  const trip = active.data ?? null;
  const pick = trip ? <ViewPick value={view} onChange={setView} /> : null;
  if (trip && view === "trip") return <ExpensesV2 key={trip.id} tripId={trip.id} asTab top={pick} />;
  return <MonthExpensesV2 top={pick} />;
}

function ViewPick({ value, onChange }: { value: View2; onChange: (v: View2) => void }) {
  const { t } = useT();
  return (
    <View style={st.pick} accessibilityRole="radiogroup">
      <Pill label={t("hv.exp.viewTrip")} on={value === "trip"} onPress={() => onChange("trip")} />
      <Pill label={t("hv.exp.viewMonth")} on={value === "month"} onPress={() => onChange("month")} />
    </View>
  );
}

/** Oy boʻyicha xarajatlar — mantiq eski «Xarajatlar» tabi (T8-1) bilan bir xil: oy jami, tasdiq kutayotgan, roʻyxat, yangi xarajat. */
function MonthExpensesV2({ top }: { top: ReactNode }) {
  const { t, locale } = useT();
  const { p } = useTheme();
  const [month, setMonth] = useState(thisMonth());
  const list = useAsync(() => myExpenses(month));
  const queue = useQueueInfo();
  const reload = list.reload;
  useFocusEffect(
    useCallback(() => {
      void reload();
    }, [reload]),
  );
  const first = useRef(true);
  useEffect(() => {
    if (first.current) {
      first.current = false;
      return;
    }
    void reload();
  }, [month, reload]);
  const queued = queue.items.filter((q) => q.kind === "driverExpense");
  const data = list.data;
  const last = month >= thisMonth();

  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <Header title={t("myexp.title")} sub={monthLabel(month, locale)} />
      <ScrollView
        contentContainerStyle={st.body}
        refreshControl={<RefreshControl refreshing={list.loading && !!data} onRefresh={() => void reload()} tintColor={p.accent} />}
      >
        {top}
        <Card style={st.monthRow}>
          <NavBtn label={t("myexp.prevMonth")} onPress={() => setMonth((m) => shiftMonth(m, -1))} icon="prev" />
          <Text style={[v2text.strong, { color: p.text, flex: 1, textAlign: "center" }]}>{monthLabel(month, locale)}</Text>
          <NavBtn label={t("myexp.nextMonth")} onPress={() => setMonth((m) => shiftMonth(m, 1))} icon="next" disabled={last} />
        </Card>
        {list.loading && !data ? (
          <View style={st.loading}>
            <ActivityIndicator color={p.accent} accessibilityLabel={t("hv.exp.monthLoading")} />
          </View>
        ) : null}
        {list.error && !data ? (
          <Card style={{ gap: 10 }}>
            <Text style={[v2text.body, { color: p.text }]}>{t("common.loadError")}</Text>
            <Btn label={t("common.retry")} variant="secondary" onPress={() => void reload()} />
          </Card>
        ) : null}
        {data ? (
          <View style={st.kpis}>
            <Card style={st.kpi}>
              <Text style={[v2text.lab, { color: p.text2 }]}>{t("myexp.month")}</Text>
              <Text style={[st.kpiValue, { color: p.text }]} numberOfLines={1} adjustsFontSizeToFit>
                {formatTiyinAuto(toTiyin(data.total))}
              </Text>
            </Card>
            <Card style={st.kpi}>
              <Text style={[v2text.lab, { color: p.text2 }]}>{t("myexp.pending")}</Text>
              <Text style={[st.kpiValue, { color: p.warn }]} numberOfLines={1} adjustsFontSizeToFit>
                {formatTiyinAuto(toTiyin(data.pending))}
              </Text>
            </Card>
          </View>
        ) : null}
        <Btn label={t("exp.add")} icon={Plus} onPress={() => router.push("/expense-new")} />
        {queued.length > 0 ? <Info>{t("exp.queued", { count: queued.length })}</Info> : null}
        {data && data.items.length === 0 && queued.length === 0 ? (
          <Text style={[v2text.body, { color: p.text2, fontSize: 14 }]}>{t("myexp.emptyMonth")}</Text>
        ) : null}
        {data?.items.map((x) => (
          <ExpenseRow key={x.id} x={x} withTrip />
        ))}
      </ScrollView>
    </View>
  );
}

function NavBtn({ label, onPress, icon, disabled }: { label: string; onPress: () => void; icon: "prev" | "next"; disabled?: boolean }) {
  const { p } = useTheme();
  const Icon = icon === "prev" ? ChevronLeft : ChevronRight;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled: !!disabled }}
      disabled={disabled}
      onPress={onPress}
      style={(s) => [st.nav, disabled && { opacity: 0.3 }, s.pressed && { opacity: 0.6 }]}
    >
      <Icon size={22} strokeWidth={1.5} color={p.text} />
    </Pressable>
  );
}

const st = StyleSheet.create({
  center: { flex: 1, alignItems: "center", justifyContent: "center" },
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  pick: { flexDirection: "row", gap: 8 },
  monthRow: { flexDirection: "row", alignItems: "center", paddingHorizontal: 4, paddingVertical: 2 },
  nav: { width: 44, height: 44, alignItems: "center", justifyContent: "center" },
  loading: { paddingVertical: 24, alignItems: "center" },
  kpis: { flexDirection: "row", gap: 8 },
  kpi: { flex: 1, paddingHorizontal: 12, paddingVertical: 10 },
  kpiValue: { fontFamily: font.bold, fontSize: 20, lineHeight: 26 },
});
