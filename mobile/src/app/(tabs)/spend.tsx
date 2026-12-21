import { useCallback, useEffect, useRef, useState } from "react";
import { Pressable, RefreshControl, ScrollView, StyleSheet, Text, View } from "react-native";
import { router, useFocusEffect } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Camera, ChevronLeft, ChevronRight, Plus } from "lucide-react-native";
import { useT, type MessageKey } from "../../i18n";
import { formatTiyin, toTiyin } from "../../lib/format";
import { monthLabel, shiftMonth, thisMonth } from "../../lib/expense-core";
import { myExpenses } from "../../lib/trips";
import { useAsync } from "../../lib/use-async";
import { useQueueInfo } from "../../lib/use-queue";
import { Card, Chip, ErrorState, Loading, Notice } from "../../ui/blocks";
import { Button } from "../../ui/parts";
import { color, font, space, text } from "../../ui/theme";
import { useTheme } from "../../ui/theme-context";
import { SpendV2 } from "../../ui/spend-v2";

/** T8-1: «Xarajatlar» boʻlimi — oy jami, tasdiq kutayotgan, roʻyxat (reysli va reyssiz, holati bilan), yangi xarajat. */
/** HV-7: «Yangi imkoniyatlar» yoqilgan boʻlsa — v2 «Xarajat» (faol reys xarajatlari + oy boʻyicha), aks holda eski ekran oʻzgarishsiz. */
export default function Spend() {
  const { newUi } = useTheme();
  return newUi ? <SpendV2 /> : <SpendV1 />;
}

function SpendV1() {
  const { t, locale } = useT();
  const insets = useSafeAreaInsets();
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

  function go(delta: number) {
    setMonth((m) => shiftMonth(m, delta));
  }

  return (
    <View style={{ flex: 1 }}>
      <View style={[styles.header, { paddingTop: insets.top + 20 }]}>
        <Text style={[text.title, { flex: 1 }]}>{t("myexp.title")}</Text>
        <Pressable accessibilityRole="button" accessibilityLabel={t("myexp.prevMonth")} onPress={() => go(-1)} hitSlop={10} style={styles.nav}>
          <ChevronLeft size={22} strokeWidth={1.5} color={color.textPrimary} />
        </Pressable>
        <Text style={text.bodyStrong}>{monthLabel(month, locale)}</Text>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={t("myexp.nextMonth")}
          onPress={() => go(1)}
          disabled={month >= thisMonth()}
          hitSlop={10}
          style={[styles.nav, month >= thisMonth() && { opacity: 0.3 }]}
        >
          <ChevronRight size={22} strokeWidth={1.5} color={color.textPrimary} />
        </Pressable>
      </View>
      <ScrollView contentContainerStyle={styles.body} refreshControl={<RefreshControl refreshing={list.loading} onRefresh={() => void reload()} />}>
        {list.loading && !data ? <Loading /> : null}
        {list.error && !data ? <ErrorState message={t("common.loadError")} retry={() => void reload()} retryLabel={t("common.retry")} /> : null}
        {data ? (
          <View style={{ flexDirection: "row", gap: space.sm }}>
            <Card style={{ flex: 1 }}>
              <Text style={text.caption}>{t("myexp.month")}</Text>
              <Text style={styles.kpi}>{formatTiyin(toTiyin(data.total), true)}</Text>
            </Card>
            <Card style={{ flex: 1 }}>
              <Text style={text.caption}>{t("myexp.pending")}</Text>
              <Text style={[styles.kpi, { color: color.warning }]}>{formatTiyin(toTiyin(data.pending), true)}</Text>
            </Card>
          </View>
        ) : null}
        {queued.length > 0 ? <Notice tone="info">{t("exp.queued", { count: queued.length })}</Notice> : null}
        {data && data.items.length === 0 && queued.length === 0 ? <Text style={[text.caption, { fontSize: 13 }]}>{t("myexp.emptyMonth")}</Text> : null}
        {data?.items.map((x) => (
          <Card key={x.id}>
            <View style={styles.spread}>
              <Text style={[text.bodyStrong, { flex: 1 }]} numberOfLines={1}>
                {x.kind === "OTHER" && x.note ? x.note : t(`exp.kind.${x.kind}` as MessageKey)}
              </Text>
              <Text style={text.bodyStrong}>{formatTiyin(toTiyin(x.amount), true)}</Text>
            </View>
            <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
              <Text style={[text.caption, { fontSize: 13 }]}>
                {x.spentAt.slice(8, 10)}.{x.spentAt.slice(5, 7)} · {x.tripNumber ?? t("myexp.noTrip")} ·
              </Text>
              <Camera size={14} strokeWidth={1.5} color={x.kind === "FUEL" && x.photos === 0 ? color.danger : color.textSecondary} />
              <Text style={[text.caption, { fontSize: 13 }]}>{x.photos}</Text>
            </View>
            <View style={{ flexDirection: "row" }}>
              <Chip
                label={t(`exp.st.${x.status}` as MessageKey)}
                tone={x.status === "APPROVED" ? "success" : x.status === "REJECTED" ? "danger" : "warning"}
              />
            </View>
            {x.rejectReason ? <Text style={[text.caption, { color: color.danger, fontSize: 13 }]}>{t("myexp.rejected", { reason: x.rejectReason })}</Text> : null}
          </Card>
        ))}
      </ScrollView>
      <View style={styles.footer}>
        <Button label={t("exp.add")} icon={Plus} onPress={() => router.push("/expense-new")} />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  header: {
    backgroundColor: color.surface,
    borderBottomWidth: 1,
    borderBottomColor: color.border,
    paddingHorizontal: 20,
    paddingBottom: 14,
    flexDirection: "row",
    alignItems: "center",
    gap: 6,
  },
  nav: { width: 36, height: 44, alignItems: "center", justifyContent: "center" },
  body: { padding: space.lg, gap: space.md, paddingBottom: 24 },
  spread: { flexDirection: "row", justifyContent: "space-between", alignItems: "center", gap: 8 },
  kpi: { fontFamily: font.bold, fontSize: 20, color: color.textPrimary },
  footer: { padding: space.lg, paddingTop: space.sm, backgroundColor: color.background },
});
