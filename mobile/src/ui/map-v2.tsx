import { useCallback, useState } from "react";
import { ActivityIndicator, Linking, Pressable, RefreshControl, ScrollView, StyleSheet, Text, View } from "react-native";
import { router, useFocusEffect } from "expo-router";
import Svg, { Path } from "react-native-svg";
import { Banknote, Box, CircleCheck, CircleX, Clock, MapPin, Navigation, PieChart, Truck, type LucideIcon } from "lucide-react-native";
import { useT, type MessageKey } from "../i18n";
import { formatTiyinAuto } from "../lib/format";
import { recordPoint } from "../lib/location";
import { loadTrip } from "../lib/trip-source";
import { mapUri, markedCount, nextStop, routeOrder, stopState, stopToCollect, stops, type StopState, type TripDetail, type TripStop } from "../lib/trip-view";
import { useAsync } from "../lib/use-async";
import type { Palette, Tone } from "./palette";
import { useTheme } from "./theme-context";
import { Btn, Card, Chip, Header, v2text } from "./v2";

// HV-6: «Xarita» v2 (dizayn: 06 Xarita). Ichki xarita (native kutubxona) — keyingi APK bilan; hozircha
// manzillar tartibi sxemasi + «Navigatorda ochish» (tashqi ilova). Masofa/vaqt API’da yoʻq — koʻrsatilmaydi.

export function MapTabV2() {
  const { t } = useT();
  const { p } = useTheme();
  const trip = useAsync(loadTrip);
  useFocusEffect(
    useCallback(() => {
      void trip.reload();
      // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []),
  );

  if (trip.loading && trip.data === undefined)
    return (
      <View style={{ flex: 1, backgroundColor: p.bg }}>
        <Header title={t("hv.tabs.map")} />
        <View style={st.center}>
          <ActivityIndicator color={p.accent} accessibilityLabel={t("hv.load.loading")} />
        </View>
      </View>
    );
  if (trip.error && trip.data === undefined)
    return (
      <View style={{ flex: 1, backgroundColor: p.bg }}>
        <Header title={t("hv.tabs.map")} />
        <View style={st.body}>
          <Card style={{ gap: 10 }}>
            <Text style={[v2text.body, { color: p.text }]}>{t("common.loadError")}</Text>
            <Btn label={t("common.retry")} variant="secondary" onPress={() => void trip.reload()} />
          </Card>
        </View>
      </View>
    );
  const active = trip.data ?? null;
  if (!active || active.stops.length === 0)
    return (
      <View style={{ flex: 1, backgroundColor: p.bg }}>
        <Header title={t("hv.tabs.map")} />
        <ScrollView contentContainerStyle={st.body} refreshControl={<RefreshControl refreshing={trip.loading} onRefresh={() => void trip.reload()} />}>
          <Card style={st.empty}>
            <View style={[st.emptyIcon, { backgroundColor: p.soft }]}>
              <Truck size={26} strokeWidth={1.5} color={p.softText} />
            </View>
            <Text style={[v2text.strong, { color: p.text, fontSize: 17 }]}>{t("home.noTrip")}</Text>
            <Text style={[v2text.body, { color: p.text2, textAlign: "center", fontSize: 14 }]}>{t("home.noTripHint")}</Text>
          </Card>
        </ScrollView>
      </View>
    );
  return <MapBody trip={active} refreshing={trip.loading} onRefresh={() => void trip.reload()} />;
}

function MapBody({ trip, refreshing, onRefresh }: { trip: TripDetail; refreshing: boolean; onRefresh: () => void }) {
  const { t } = useT();
  const { p } = useTheme();
  const total = trip.stops.length;
  const done = markedCount(trip);
  const next = nextStop(trip);
  const order = routeOrder(trip).filter((s) => s.id !== next?.id);
  const inTransit = trip.status === "IN_TRANSIT";
  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <Header title={t("hv.tabs.map")} sub={t("hv.map.sub", { total, done })} />
      <ScrollView contentContainerStyle={st.body} refreshControl={<RefreshControl refreshing={refreshing} onRefresh={onRefresh} />}>
        <Scheme trip={trip} nextId={next?.id ?? null} />
        {trip.status === "PLANNED" ? (
          <Card style={{ gap: 10 }}>
            <Text style={[v2text.body, { color: p.text2, fontSize: 14 }]}>{t("hv.map.planned")}</Text>
            <Btn label={t("hv.map.loadTrip")} icon={Truck} variant="secondary" onPress={() => router.navigate("/home")} />
          </Card>
        ) : null}
        {next ? (
          <NextCard trip={trip} stop={next} canArrive={inTransit} />
        ) : (
          <Card highlight style={st.empty}>
            <CircleCheck size={28} strokeWidth={1.5} color={p.ok} />
            <Text style={[v2text.strong, { color: p.text, fontSize: 17 }]}>{t("route.allMarked")}</Text>
            <Btn label={t("hv.map.loadTrip")} icon={Truck} onPress={() => router.navigate("/home")} style={{ alignSelf: "stretch", marginTop: 6 }} />
          </Card>
        )}
        {order.length > 0 ? (
          <>
            <View style={st.between}>
              <Text style={[v2text.strong, { color: p.text, fontSize: 14 }]}>{t("hv.map.order")}</Text>
            </View>
            {order.map((s) => (
              <StopRow key={s.id} stop={s} />
            ))}
          </>
        ) : null}
      </ScrollView>
    </View>
  );
}

type PinKind = StopState | "next";

function pinColor(p: Palette, kind: PinKind): string {
  switch (kind) {
    case "ok":
      return p.ok;
    case "half":
      return p.warn;
    case "no":
      return p.danger;
    case "next":
      return p.accent;
    default:
      return p.text2;
  }
}

const COLS = 4;
const ROW_H = 64;
const PAD = 28;

/** Sxematik «xarita»: bekatlar tartib boʻyicha ilon izi shaklida (haqiqiy joylashuv emas — ochiq aytiladi). */
function Scheme({ trip, nextId }: { trip: TripDetail; nextId: number | null }) {
  const { t } = useT();
  const { p, scheme } = useTheme();
  const [width, setWidth] = useState(0);
  const list = stops(trip);
  const rows = Math.ceil(list.length / COLS);
  const height = rows * ROW_H + PAD;
  const step = width > 0 ? (width - PAD * 2) / Math.max(COLS - 1, 1) : 0;
  const pts = list.map((s, i) => {
    const row = Math.floor(i / COLS);
    const col = row % 2 === 0 ? i % COLS : COLS - 1 - (i % COLS);
    return { s, x: PAD + col * step, y: PAD / 2 + ROW_H / 2 + row * ROW_H };
  });
  const path = pts.map((q, i) => `${i === 0 ? "M" : "L"}${q.x.toFixed(1)} ${q.y.toFixed(1)}`).join(" ");
  return (
    <Card style={{ padding: 0, overflow: "hidden" }}>
      <View
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
        onLayout={(e) => setWidth(e.nativeEvent.layout.width)}
        style={{ height, backgroundColor: p.map }}
      >
        {width > 0 ? (
          <>
            <Svg width={width} height={height} style={StyleSheet.absoluteFill}>
              <Path d={path} fill="none" stroke={p.road} strokeWidth={10} strokeLinecap="round" strokeLinejoin="round" />
              <Path d={path} fill="none" stroke={p.accent} strokeWidth={3} strokeDasharray="2 8" strokeLinecap="round" strokeLinejoin="round" />
            </Svg>
            {pts.map(({ s, x, y }) => {
              const kind: PinKind = s.id === nextId ? "next" : stopState(s);
              const size = kind === "next" ? 36 : 28;
              return (
                <View
                  key={s.id}
                  style={[
                    st.pin,
                    {
                      left: x - size / 2,
                      top: y - size / 2,
                      width: size,
                      height: size,
                      borderRadius: size / 2,
                      backgroundColor: pinColor(p, kind),
                      borderColor: kind === "next" ? p.soft : p.card,
                      borderWidth: kind === "next" ? 4 : 2,
                    },
                  ]}
                >
                  <Text style={[st.pinText, { color: scheme === "dark" ? p.bg : p.onPrimary, fontSize: kind === "next" ? 14 : 12 }]}>{s.seq}</Text>
                </View>
              );
            })}
          </>
        ) : null}
      </View>
      <View style={st.legendBox}>
        <View style={[st.row, { gap: 6, flexWrap: "wrap" }]}>
          <Chip tone="accent" icon={MapPin} label={t("hv.map.legendNext")} />
          <Chip tone="ok" icon={CircleCheck} label={t("route.delivered")} />
          <Chip tone="warn" icon={PieChart} label={t("route.partial")} />
          <Chip tone="danger" icon={CircleX} label={t("route.undelivered")} />
          <Chip tone="neutral" icon={Clock} label={t("hv.route.wait")} />
        </View>
        <Text style={[v2text.lab, { color: p.text2 }]}>
          <Text style={{ fontFamily: v2text.section.fontFamily }}>{t("hv.map.scheme")}: </Text>
          {t("hv.map.schemeHint")}
        </Text>
      </View>
    </Card>
  );
}

function NextCard({ trip, stop, canArrive }: { trip: TripDetail; stop: TripStop; canArrive: boolean }) {
  const { t } = useT();
  const { p } = useTheme();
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
          <Chip tone="warn" icon={Banknote} label={t("hv.route.cash", { amount: formatTiyinAuto(collect) })} />
        ) : (
          <Chip tone="neutral" label={t(`pay.${stop.paymentType}` as MessageKey)} />
        )}
      </View>
      <View style={[st.row, { gap: 8 }]}>
        <Btn
          label={t("hv.map.navigate")}
          icon={Navigation}
          variant="secondary"
          disabled={!map}
          onPress={() => map && void Linking.openURL(map)}
          style={{ flex: 1 }}
        />
        {canArrive ? (
          <Btn
            label={t("route.arrived")}
            icon={MapPin}
            onPress={() => {
              void recordPoint(trip.id, stop.id, "ARRIVED");
              router.push({ pathname: "/stop/[id]", params: { id: String(stop.id), trip: String(trip.id) } });
            }}
            style={{ flex: 1, minHeight: 48 }}
          />
        ) : null}
      </View>
    </Card>
  );
}

const STATE: Record<StopState, { tone: Tone; icon: LucideIcon; key: MessageKey }> = {
  ok: { tone: "ok", icon: CircleCheck, key: "route.delivered" },
  half: { tone: "warn", icon: PieChart, key: "route.partial" },
  no: { tone: "danger", icon: CircleX, key: "route.undelivered" },
  wait: { tone: "neutral", icon: Clock, key: "hv.route.wait" },
};

/** Navbatdagi/belgilangan manzil: tartib raqami, mijoz, manzil, holat; navbatdagisini navigatorda ochish. */
function StopRow({ stop }: { stop: TripStop }) {
  const { t } = useT();
  const { p } = useTheme();
  const state = stopState(stop);
  const s = STATE[state];
  const map = state === "wait" ? mapUri(stop.address) : null;
  return (
    <Card style={st.stopRow}>
      <Text style={[st.seq, { color: p.text2 }]}>{stop.seq}</Text>
      <View style={{ flex: 1, minWidth: 0, gap: 4 }}>
        <Text style={[v2text.body, { color: p.text, fontSize: 14 }]} numberOfLines={1}>
          {stop.customer}
        </Text>
        <Text style={[v2text.lab, { color: p.text2 }]} numberOfLines={1}>
          {stop.address ?? t("route.noAddress")}
        </Text>
        <View style={st.row}>
          <Chip tone={s.tone} icon={s.icon} label={t(s.key)} />
        </View>
      </View>
      {map ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={t("hv.map.navigateA11y", { customer: stop.customer })}
          onPress={() => void Linking.openURL(map)}
          style={({ pressed }) => [st.navBtn, { borderColor: p.line, backgroundColor: p.card }, pressed && { opacity: 0.7 }]}
        >
          <Navigation size={20} strokeWidth={1.5} color={p.softText} />
        </Pressable>
      ) : null}
    </Card>
  );
}

const st = StyleSheet.create({
  center: { flex: 1, alignItems: "center", justifyContent: "center" },
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  row: { flexDirection: "row", alignItems: "center" },
  between: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 8, marginTop: 6 },
  kicker: { fontFamily: v2text.section.fontFamily, fontSize: 12, lineHeight: 16 },
  customer: { fontFamily: v2text.section.fontFamily, fontSize: 19, lineHeight: 25, marginTop: 4 },
  empty: { alignItems: "center", gap: 8, paddingVertical: 24 },
  emptyIcon: { width: 56, height: 56, borderRadius: 28, alignItems: "center", justifyContent: "center" },
  pin: { position: "absolute", alignItems: "center", justifyContent: "center" },
  pinText: { fontFamily: v2text.section.fontFamily },
  legendBox: { paddingHorizontal: 14, paddingVertical: 12, gap: 8 },
  stopRow: { flexDirection: "row", alignItems: "center", gap: 10, paddingVertical: 9 },
  seq: { width: 22, fontFamily: v2text.section.fontFamily, fontSize: 14 },
  navBtn: { width: 44, height: 44, borderRadius: 12, borderWidth: 1, alignItems: "center", justifyContent: "center" },
});
