import { useCallback, useEffect, useState } from "react";
import { ActivityIndicator, Linking, Pressable, RefreshControl, ScrollView, StyleSheet, Text, View } from "react-native";
import { router, useFocusEffect } from "expo-router";
import { Banknote, Box, CloudOff, CircleCheck, CircleX, Clock, MapPin, Navigation, Phone, PieChart, Truck, X, type LucideIcon } from "lucide-react-native";
import { useT, type MessageKey } from "../i18n";
import { ApiError } from "../lib/api";
import { formatDate, formatTiyin, formatTime, weekStart, weekday } from "../lib/format";
import { recordPoint } from "../lib/location";
import { getMe, type Me } from "../lib/session";
import { isOffline, loadTrip } from "../lib/trip-source";
import { finishTrip, myHistory } from "../lib/trips";
import {
  cashInHand,
  cashToCollect,
  loadedCount,
  mapUri,
  markedCount,
  nextStop,
  outcomeCounts,
  stopState,
  stops,
  stopToCollect,
  telUri,
  weekStats,
  type StopState,
  type TripDetail,
  type TripStop,
} from "../lib/trip-view";
import { useAsync } from "../lib/use-async";
import { useQueueInfo } from "../lib/use-queue";
import type { Tone } from "./palette";
import { useTheme } from "./theme-context";
import { firstName } from "./trip-parts";
import { TripSummary } from "./trip-summary";
import { Btn, Card, Chip, Header, Stat, v2text } from "./v2";

// HV-3: «Reys» boʻlimi v2 (dizayn: 03 Bugun, 05 Reys). Faqat «Yangi imkoniyatlar» yoqilganda; mantiq eski ekran bilan bir xil.

export function TripTabV2() {
  const { t } = useT();
  const { p } = useTheme();
  const trip = useAsync(loadTrip);
  const [summary, setSummary] = useState<TripDetail | null>(null);
  const [dismissed, setDismissed] = useState<number | null>(null);
  const [me, setMe] = useState<Me | null>(null);
  useEffect(() => {
    void getMe().then(setMe);
  }, []);
  useFocusEffect(
    useCallback(() => {
      void trip.reload();
      // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []),
  );

  if (trip.loading && trip.data === undefined)
    return (
      <View style={[st.center, { backgroundColor: p.bg }]}>
        <ActivityIndicator color={p.accent} />
      </View>
    );
  if (trip.error && trip.data === undefined)
    return (
      <View style={{ flex: 1, backgroundColor: p.bg }}>
        <Header title={t("hv.tabs.trip")} />
        <View style={st.body}>
          <Card style={{ gap: 10 }}>
            <Text style={[v2text.body, { color: p.text }]}>{t("common.loadError")}</Text>
            <Btn label={t("common.retry")} variant="secondary" onPress={() => void trip.reload()} />
          </Card>
        </View>
      </View>
    );
  const active = trip.data ?? null;
  // Yakun ekrani — HV-7 da v2 koʻrinishga oʻtadi
  if (summary && dismissed !== summary.id) return <TripSummary trip={summary} onHome={() => setDismissed(summary.id)} />;
  if (active?.status === "RETURN_WAIT" && dismissed !== active.id) return <TripSummary trip={active} onHome={() => setDismissed(active.id)} />;
  if (active?.status === "IN_TRANSIT")
    return (
      <RouteV2
        trip={active}
        refreshing={trip.loading}
        onRefresh={() => void trip.reload()}
        onFinished={(status) => {
          setSummary({ ...active, status });
          void trip.reload();
        }}
      />
    );
  return <Today me={me} trip={active?.status === "PLANNED" ? active : null} refreshing={trip.loading} onRefresh={() => void trip.reload()} />;
}

/** «Bugun»: tayinlangan reys kartasi (yoki reys yoʻq) va «Bu hafta». */
function Today({ me, trip, refreshing, onRefresh }: { me: Me | null; trip: TripDetail | null; refreshing: boolean; onRefresh: () => void }) {
  const { t } = useT();
  const { p } = useTheme();
  const history = useAsync(myHistory);
  const name = firstName(me?.fullName);
  const now = new Date();
  const week = weekStats(history.data ?? [], weekStart(now));
  // Yuklanmagan/xato — «0» emas, «—» (notoʻgʻri raqam koʻrsatilmasin)
  const weekReady = history.data !== undefined;
  const loaded = trip ? loadedCount(trip) : 0;
  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <Header title={name ? t("home.hello", { name }) : t("home.helloNoName")} sub={`${t(`weekday.${weekday(now)}` as MessageKey)}, ${formatDate(now)}`} />
      <ScrollView
        contentContainerStyle={st.body}
        refreshControl={
          <RefreshControl
            refreshing={refreshing}
            onRefresh={() => {
              onRefresh();
              void history.reload();
            }}
          />
        }
      >
        {trip ? (
          <Card highlight>
            <View style={st.between}>
              <Text style={[st.kicker, { color: p.softText }]}>{t("hv.home.ready")}</Text>
              <Chip tone="accent" icon={Clock} label={t("hv.home.planned")} />
            </View>
            <Text style={[st.number, { color: p.text }]}>{trip.number}</Text>
            <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.home.vehicle", { plate: trip.plateNumber })}</Text>
            <View style={st.stats}>
              <Stat label={t("hv.home.stops")} value={String(trip.stops.length)} />
              <Stat label={t("hv.home.boxes")} value={String(trip.places)} />
            </View>
            <View style={[st.between, st.dashed, { borderTopColor: p.line }]}>
              <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.home.cash")}</Text>
              <Text style={[v2text.strong, { color: p.text }]}>{formatTiyin(cashToCollect(trip), true)}</Text>
            </View>
            <Btn label={t(loaded > 0 ? "hv.home.continueLoad" : "hv.home.startLoad")} icon={Box} onPress={() => router.push("/load")} />
            <Text style={[v2text.lab, { color: p.text2, textAlign: "center", marginTop: 8 }]}>{t("hv.home.loadHint")}</Text>
          </Card>
        ) : (
          <Card style={st.empty}>
            <View style={[st.emptyIcon, { backgroundColor: p.soft }]}>
              <Truck size={26} strokeWidth={1.5} color={p.softText} />
            </View>
            <Text style={[v2text.strong, { color: p.text, fontSize: 17 }]}>{t("home.noTrip")}</Text>
            <Text style={[v2text.body, { color: p.text2, textAlign: "center", fontSize: 14 }]}>{t("home.noTripHint")}</Text>
          </Card>
        )}
        <View style={st.between}>
          <Text style={[v2text.strong, { color: p.text, fontSize: 14 }]}>{t("hv.home.week")}</Text>
          <Pressable accessibilityRole="link" hitSlop={8} onPress={() => router.navigate("/history")} style={st.link}>
            <Text style={[st.linkText, { color: p.softText }]}>{t("hv.home.history")}</Text>
          </Pressable>
        </View>
        <View style={st.stats}>
          <WeekStat label={t("hv.home.weekTrips")} value={weekReady ? week.trips : null} />
          <WeekStat label={t("hv.home.weekStops")} value={weekReady ? week.stops : null} />
          <WeekStat label={t("hv.home.weekDelivered")} value={weekReady ? week.delivered : null} />
        </View>
        {history.error && history.data === undefined ? (
          <Card style={{ gap: 8 }}>
            <Text style={[v2text.lab, { color: p.text2 }]}>{t("common.loadError")}</Text>
            <Btn label={t("common.retry")} variant="secondary" onPress={() => void history.reload()} />
          </Card>
        ) : null}
      </ScrollView>
    </View>
  );
}

function WeekStat({ label, value }: { label: string; value: number | null }) {
  const { p } = useTheme();
  return (
    <Card style={[st.weekStat]}>
      <Text style={[v2text.lab, { color: p.text2 }]}>{label}</Text>
      <Text style={[st.big, { color: p.text }]}>{value ?? "—"}</Text>
    </Card>
  );
}

/** «Reys» (yoʻlda): qoʻldagi naqd, keyingi manzil, manzillar roʻyxati. */
function RouteV2({
  trip,
  refreshing,
  onRefresh,
  onFinished,
}: {
  trip: TripDetail;
  refreshing: boolean;
  onRefresh: () => void;
  onFinished: (status: TripDetail["status"]) => void;
}) {
  const { t } = useT();
  const { p } = useTheme();
  const all = stops(trip);
  const done = markedCount(trip);
  const next = nextStop(trip);
  // Avval navbatdagilar (tartib boʻyicha), keyin belgilanganlar (oxirgisi tepada) — dizayn 05
  const rest = [...all.filter((s) => !s.outcome && s.id !== next?.id), ...all.filter((s) => !!s.outcome).reverse()];
  const counts = outcomeCounts(trip);
  const queue = useQueueInfo();
  const sub = trip.startedAt ? t("hv.route.started", { number: trip.number, time: formatTime(trip.startedAt) }) : trip.number;
  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <Header
        title={t("hv.route.title", { done, total: all.length })}
        sub={sub}
        // Reys telefondagi nusxadan (internet yoʻq), navbat boʻsh — chip baribir «Oflayn» desin
        right={isOffline() && queue.count === 0 ? <Chip tone="warn" icon={CloudOff} label={t("route.offline")} /> : undefined}
      />
      <ScrollView contentContainerStyle={st.body} refreshControl={<RefreshControl refreshing={refreshing} onRefresh={onRefresh} />}>
        <View style={st.stats}>
          <MoneyStat icon={Banknote} label={t("route.cash")} value={formatTiyin(cashInHand(trip), true)} />
          <MoneyStat label={t("hv.route.toCollect")} value={formatTiyin(cashToCollect(trip), true)} />
        </View>
        {queue.failed.length > 0 ? (
          <Pressable accessibilityRole="button" accessibilityLabel={t("sheet.close")} onPress={() => void queue.dismiss()}>
            <View style={[st.failed, { backgroundColor: p.dangerBg }]}>
              <Text style={[v2text.lab, { color: p.danger, flex: 1, fontSize: 13 }]}>
                {t("route.queueFailed", { count: queue.failed.length, detail: queue.failed[queue.failed.length - 1]?.detail ?? "" })}
              </Text>
              <X size={16} strokeWidth={1.5} color={p.danger} />
            </View>
          </Pressable>
        ) : null}
        {next ? <NextStop trip={trip} stop={next} /> : <Finish trip={trip} queued={queue.count} onFinished={onFinished} />}
        {rest.length > 0 ? (
          <>
            <View style={st.between}>
              <Text style={[v2text.strong, { color: p.text, fontSize: 14 }]}>{t("hv.route.stops")}</Text>
              <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.route.progress", { done: counts.delivered, partial: counts.partial })}</Text>
            </View>
            {rest.map((s) => (
              <StopRow key={s.id} stop={s} />
            ))}
          </>
        ) : null}
        {next ? <Text style={[v2text.lab, { color: p.text2, textAlign: "center", paddingVertical: 10 }]}>{t("hv.route.finishHint")}</Text> : null}
      </ScrollView>
    </View>
  );
}

function MoneyStat({ icon: Icon, label, value }: { icon?: LucideIcon; label: string; value: string }) {
  const { p } = useTheme();
  return (
    <Card style={st.weekStat}>
      <View style={[st.row, { gap: 5 }]}>
        {Icon ? <Icon size={14} strokeWidth={1.5} color={p.text2} /> : null}
        <Text style={[v2text.lab, { color: p.text2 }]}>{label}</Text>
      </View>
      <Text style={[st.big, { color: p.text }]} numberOfLines={1} adjustsFontSizeToFit>
        {value}
      </Text>
    </Card>
  );
}

function NextStop({ trip, stop }: { trip: TripDetail; stop: TripStop }) {
  const { t } = useT();
  const { p } = useTheme();
  const tel = telUri(stop.phone);
  const map = mapUri(stop.address);
  const collect = stopToCollect(stop);
  return (
    <Card highlight>
      <Text style={[st.kicker, { color: p.softText }]}>{t("hv.route.next", { seq: stop.seq })}</Text>
      <Text style={[st.customer, { color: p.text }]}>{stop.customer}</Text>
      <View style={[st.row, { gap: 6, alignItems: "flex-start" }]}>
        <MapPin size={14} strokeWidth={1.5} color={p.text2} style={{ marginTop: 2 }} />
        <Text style={[v2text.lab, { color: p.text2, flex: 1 }]}>{stop.address ?? t("route.noAddress")}</Text>
      </View>
      <View style={[st.row, { gap: 6, marginVertical: 10, flexWrap: "wrap" }]}>
        <Chip tone="accent" icon={Box} label={t("hv.route.boxes", { count: stop.places })} />
        {collect > 0n ? (
          <Chip tone="warn" icon={Banknote} label={t("hv.route.cash", { amount: formatTiyin(collect, true) })} />
        ) : (
          <Chip tone="neutral" label={t(`pay.${stop.paymentType}` as MessageKey)} />
        )}
      </View>
      <View style={[st.row, { gap: 8, marginBottom: 8 }]}>
        <Btn
          label={t("route.road")}
          icon={Navigation}
          variant="secondary"
          disabled={!map}
          onPress={() => map && void Linking.openURL(map)}
          style={{ flex: 1 }}
        />
        <Btn label={t("route.call")} icon={Phone} variant="secondary" disabled={!tel} onPress={() => tel && void Linking.openURL(tel)} style={{ flex: 1 }} />
      </View>
      <Btn
        label={t("route.arrived")}
        icon={MapPin}
        onPress={() => {
          void recordPoint(trip.id, stop.id, "ARRIVED");
          router.push({ pathname: "/stop/[id]", params: { id: String(stop.id), trip: String(trip.id) } });
        }}
      />
    </Card>
  );
}

const STATE: Record<StopState, { tone: Tone; icon: LucideIcon; key: MessageKey }> = {
  ok: { tone: "ok", icon: CircleCheck, key: "route.delivered" },
  half: { tone: "warn", icon: PieChart, key: "route.partial" },
  no: { tone: "danger", icon: CircleX, key: "route.undelivered" },
  wait: { tone: "neutral", icon: Clock, key: "hv.route.wait" },
};

function StopRow({ stop }: { stop: TripStop }) {
  const { t } = useT();
  const { p } = useTheme();
  const s = STATE[stopState(stop)];
  return (
    <Card style={st.stopRow}>
      <Text style={[st.seq, { color: p.text2 }]}>{stop.seq}</Text>
      <View style={{ flex: 1, minWidth: 0 }}>
        <Text style={[v2text.body, { color: p.text, fontSize: 14 }]} numberOfLines={1}>
          {stop.customer}
        </Text>
        <Text style={[v2text.lab, { color: p.text2 }]} numberOfLines={1}>
          {t("hv.route.restSub", { boxes: stop.places, payment: t(`pay.${stop.paymentType}` as MessageKey) })}
        </Text>
      </View>
      <Chip tone={s.tone} icon={s.icon} label={t(s.key)} />
    </Card>
  );
}

function Finish({ trip, queued, onFinished }: { trip: TripDetail; queued: number; onFinished: (status: TripDetail["status"]) => void }) {
  const { t } = useT();
  const { p } = useTheme();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function finish() {
    setBusy(true);
    setError(null);
    try {
      const r = await finishTrip(trip.id);
      onFinished(r.status);
    } catch (e) {
      setError(e instanceof ApiError && e.problem.status > 0 && e.problem.detail ? e.problem.detail : t("common.saveError"));
      setBusy(false);
    }
  }
  return (
    <Card highlight style={st.empty}>
      <CircleCheck size={28} strokeWidth={1.5} color={p.ok} />
      <Text style={[v2text.strong, { color: p.text, fontSize: 17 }]}>{t("route.allMarked")}</Text>
      <Text style={[v2text.body, { color: p.text2, textAlign: "center", fontSize: 14 }]}>{t(queued > 0 ? "finish.waitQueue" : "finish.ctaHint")}</Text>
      {error ? (
        <View style={[st.failed, { backgroundColor: p.dangerBg, alignSelf: "stretch" }]}>
          <Text style={[v2text.lab, { color: p.danger, fontSize: 13 }]}>{error}</Text>
        </View>
      ) : null}
      <Btn label={t("finish.cta")} loading={busy} disabled={queued > 0 || busy} onPress={() => void finish()} style={{ alignSelf: "stretch", marginTop: 6 }} />
    </Card>
  );
}

const st = StyleSheet.create({
  center: { flex: 1, alignItems: "center", justifyContent: "center" },
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  row: { flexDirection: "row", alignItems: "center" },
  between: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 8 },
  kicker: { fontFamily: v2text.section.fontFamily, fontSize: 12, lineHeight: 16 },
  number: { fontFamily: v2text.section.fontFamily, fontSize: 22, lineHeight: 28, marginTop: 6 },
  customer: { fontFamily: v2text.section.fontFamily, fontSize: 19, lineHeight: 25, marginTop: 4 },
  stats: { flexDirection: "row", gap: 8, marginVertical: 6 },
  dashed: { borderTopWidth: 1, borderStyle: "dashed", paddingVertical: 10, marginBottom: 4 },
  empty: { alignItems: "center", gap: 8, paddingVertical: 24 },
  emptyIcon: { width: 56, height: 56, borderRadius: 28, alignItems: "center", justifyContent: "center" },
  link: { minHeight: 36, justifyContent: "center" },
  linkText: { fontFamily: v2text.section.fontFamily, fontSize: 13 },
  weekStat: { flex: 1, paddingHorizontal: 12, paddingVertical: 10 },
  big: { fontFamily: v2text.section.fontFamily, fontSize: 18, lineHeight: 24 },
  failed: { flexDirection: "row", gap: 8, alignItems: "center", borderRadius: 12, padding: 12 },
  stopRow: { flexDirection: "row", alignItems: "center", gap: 10, paddingVertical: 9 },
  seq: { width: 22, fontFamily: v2text.section.fontFamily, fontSize: 14 },
});
