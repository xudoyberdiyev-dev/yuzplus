import { useState } from "react";
import { ActivityIndicator, KeyboardAvoidingView, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
import { Redirect, router } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Check, CheckCheck, Package, Truck, TriangleAlert } from "lucide-react-native";
import { useT } from "../i18n";
import { ApiError } from "../lib/api";
import { acceptLoad, loadAll, myTrip, startTrip } from "../lib/trips";
import { allLoaded, loadedCount, loadRowState, stops, type TripDetail, type TripStop } from "../lib/trip-view";
import { useAsync } from "../lib/use-async";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { Btn, Card, Chip, Header, v2text } from "./v2";

// HV-4: «Yuklash» v2 (dizayn: 04 Yuklash). Faqat «Yangi imkoniyatlar» yoqilganda; mantiq eski ekran (HD1) bilan bir xil:
// ✓ — hujjatdagi son toʻgʻri; «Farq bor» — sanagan son va sabab; «Hammasi toʻgʻri»; hammasi qabul qilingach — «Reysni boshlash».

export function LoadV2() {
  const { t } = useT();
  const { p } = useTheme();
  const trip = useAsync(myTrip);

  if (trip.loading && trip.data === undefined)
    return (
      <View style={[st.center, { backgroundColor: p.bg }]}>
        <ActivityIndicator color={p.accent} accessibilityLabel={t("hv.load.loading")} />
      </View>
    );
  if (trip.error && trip.data === undefined)
    return (
      <View style={{ flex: 1, backgroundColor: p.bg }}>
        <Header title={t("hv.load.screen")} sub={t("hv.load.sub")} back />
        <View style={st.body}>
          <Card style={{ gap: 10 }}>
            <Text style={[v2text.body, { color: p.text }]}>{t("common.loadError")}</Text>
            <Btn label={t("common.retry")} variant="secondary" onPress={() => void trip.reload()} />
          </Card>
        </View>
      </View>
    );
  const data = trip.data;
  if (!data || data.status !== "PLANNED") return <Redirect href="/home" />;
  return <LoadBody data={data} onChange={trip.set} reload={trip.reload} />;
}

function LoadBody({ data, onChange, reload }: { data: TripDetail; onChange: (d: TripDetail) => void; reload: () => Promise<unknown> }) {
  const { t } = useT();
  const { p } = useTheme();
  const insets = useSafeAreaInsets();
  const [counts, setCounts] = useState<Record<number, string>>({});
  const [reasons, setReasons] = useState<Record<number, string>>({});
  const [diffOpen, setDiffOpen] = useState<number | null>(null);
  const [busy, setBusy] = useState<number | "start" | "all" | null>(null);
  const [error, setError] = useState<string | null>(null);

  function failure(e: unknown) {
    setError(e instanceof ApiError && e.problem.status > 0 && e.problem.detail ? e.problem.detail : t("common.saveError"));
  }

  async function accept(stop: TripStop, withDiff: boolean) {
    const places = withDiff ? Number(counts[stop.id] ?? "") : null;
    const reason = withDiff ? (reasons[stop.id] ?? "").trim() : null;
    if (withDiff && (places === null || !Number.isInteger(places) || places < 0 || !reason)) return;
    setBusy(stop.id);
    setError(null);
    try {
      onChange(await acceptLoad(data.id, stop.id, places, reason));
      setDiffOpen(null);
    } catch (e) {
      failure(e);
    } finally {
      setBusy(null);
    }
  }

  async function acceptAll() {
    setBusy("all");
    setError(null);
    try {
      await loadAll(data.id);
      await reload();
    } catch (e) {
      failure(e);
    } finally {
      setBusy(null);
    }
  }

  async function start() {
    setBusy("start");
    setError(null);
    try {
      await startTrip(data.id);
      router.replace("/home");
    } catch (e) {
      failure(e);
      setBusy(null);
    }
  }

  const list = stops(data);
  const done = loadedCount(data);
  const ready = allLoaded(data);
  const pct = list.length > 0 ? Math.round((done / list.length) * 100) : 0;
  return (
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: p.bg }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <Header title={t("hv.load.title", { done, total: list.length })} sub={`${data.number} · ${t("hv.load.sub")}`} back />
      <View style={st.top}>
        <View
          accessible
          accessibilityRole="progressbar"
          accessibilityLabel={t("load.progress", { done, total: list.length })}
          accessibilityValue={{ min: 0, max: list.length, now: done }}
          style={[st.bar, { backgroundColor: p.line }]}
        >
          <View style={[st.barFill, { width: `${pct}%`, backgroundColor: p.accent }]} />
        </View>
        <Text style={[v2text.lab, { color: p.text2, marginTop: 6 }]}>{t("hv.load.hint")}</Text>
      </View>
      <ScrollView contentContainerStyle={st.body} keyboardShouldPersistTaps="handled">
        {list.map((stop) => {
          const state = loadRowState(stop);
          const open = state === "wait" && diffOpen === stop.id;
          const raw = counts[stop.id] ?? "";
          const n = Number(raw);
          const entered = raw !== "" && Number.isInteger(n) && n >= 0 && n !== stop.places;
          const reason = (reasons[stop.id] ?? "").trim();
          return (
            <Card key={stop.id} style={st.rowCard}>
              <View style={st.row}>
                <Text style={[st.seq, { color: p.text2 }]}>{stop.seq}</Text>
                <View style={{ flex: 1, minWidth: 0 }}>
                  <Text style={[st.name, { color: p.text }]} numberOfLines={2}>
                    {stop.customer}
                  </Text>
                  <Text style={[v2text.lab, { color: p.text2 }]}>
                    {stop.orderNumber} · <Text style={{ fontFamily: font.semibold, color: p.text }}>{t("load.boxes", { count: stop.places })}</Text>
                  </Text>
                  {state === "diff" ? (
                    <Text style={[v2text.lab, { color: p.warn, marginTop: 2 }]}>
                      {t("hv.load.taken", { count: stop.loadedPlaces ?? 0, total: stop.places, reason: stop.loadNote ?? "" })}
                    </Text>
                  ) : null}
                  {state === "wait" && !open ? (
                    <Pressable accessibilityRole="button" onPress={() => setDiffOpen(stop.id)} disabled={busy !== null} hitSlop={{ top: 6, bottom: 6, left: 6, right: 24 }} style={st.diffLink}>
                      <Text style={[st.diffText, { color: p.warn }]}>{t("load.diffOpen")}</Text>
                    </Pressable>
                  ) : null}
                </View>
                {state === "ok" ? (
                  <View accessible accessibilityLabel={t("hv.load.acceptedA11y", { customer: stop.customer })} style={[st.box, { backgroundColor: p.okBg }]}>
                    <Check size={24} strokeWidth={1.5} color={p.ok} />
                  </View>
                ) : state === "diff" ? (
                  <View accessible accessibilityLabel={t("hv.load.diffA11y", { customer: stop.customer })} style={[st.box, { backgroundColor: p.warnBg }]}>
                    <TriangleAlert size={22} strokeWidth={1.5} color={p.warn} />
                  </View>
                ) : (
                  <Pressable
                    accessibilityRole="checkbox"
                    accessibilityState={{ checked: false, disabled: busy !== null }}
                    accessibilityLabel={t("load.check", { customer: stop.customer })}
                    onPress={() => void accept(stop, false)}
                    disabled={busy !== null}
                    hitSlop={6}
                    style={(s) => [st.box, st.boxWait, { borderColor: p.accent, backgroundColor: p.card }, s.pressed && { opacity: 0.7 }]}
                  >
                    {busy === stop.id ? <ActivityIndicator color={p.softText} /> : <Check size={24} strokeWidth={1.5} color={p.softText} />}
                  </Pressable>
                )}
              </View>
              {open ? (
                <View style={{ gap: 8, marginTop: 10 }}>
                  <Text style={[v2text.section, { color: p.text }]} nativeID={`cnt-${stop.id}`}>
                    {t("load.counted")}
                  </Text>
                  <View style={[st.input, { borderColor: entered ? p.warn : p.accent, backgroundColor: p.card }]}>
                    <TextInput
                      accessibilityLabelledBy={`cnt-${stop.id}`}
                      accessibilityLabel={t("load.counted")}
                      value={raw}
                      onChangeText={(v) => setCounts({ ...counts, [stop.id]: v.replace(/\D/g, "").slice(0, 4) })}
                      keyboardType="number-pad"
                      autoFocus
                      style={[st.field, { color: p.text }]}
                    />
                    {entered ? (
                      <Chip tone="warn" icon={TriangleAlert} label={t("load.diff", { diff: n - stop.places > 0 ? `+${n - stop.places}` : String(n - stop.places) })} />
                    ) : null}
                  </View>
                  <TextInput
                    accessibilityLabel={t("load.reason")}
                    placeholder={t("load.reason")}
                    placeholderTextColor={p.text2}
                    value={reasons[stop.id] ?? ""}
                    onChangeText={(v) => setReasons({ ...reasons, [stop.id]: v.slice(0, 300) })}
                    style={[st.reason, { borderColor: p.line, color: p.text, backgroundColor: p.card }]}
                  />
                  <View style={st.row}>
                    <Btn label={t("exp.cancel")} variant="ghost" disabled={busy !== null} onPress={() => setDiffOpen(null)} style={{ flex: 1 }} />
                    <Btn
                      label={t("load.accept")}
                      icon={Package}
                      variant="secondary"
                      loading={busy === stop.id}
                      disabled={!entered || !reason || busy !== null}
                      onPress={() => void accept(stop, true)}
                      style={{ flex: 1 }}
                    />
                  </View>
                </View>
              ) : null}
            </Card>
          );
        })}
        {error ? (
          <Card style={{ backgroundColor: p.dangerBg, borderColor: p.dangerBg }}>
            <Text accessibilityRole="alert" style={[v2text.body, { color: p.danger, fontSize: 14 }]}>
              {error}
            </Text>
          </Card>
        ) : null}
        <Pressable accessibilityRole="link" onPress={() => router.push(`/expenses?trip=${data.id}`)} hitSlop={8} style={st.link}>
          <Text style={[st.diffText, { color: p.softText, fontSize: 13 }]}>{t("exp.title")}</Text>
        </Pressable>
      </ScrollView>
      <View style={[st.footer, { backgroundColor: p.card, borderTopColor: p.line, paddingBottom: insets.bottom + 16 }]}>
        {ready ? (
          <Btn label={t("load.start")} icon={Truck} disabled={busy !== null} loading={busy === "start"} onPress={() => void start()} />
        ) : (
          <>
            <Btn label={t("load.allOk")} icon={CheckCheck} variant="secondary" disabled={busy !== null} loading={busy === "all"} onPress={() => void acceptAll()} />
            <View accessible accessibilityRole="button" accessibilityState={{ disabled: true }} accessibilityHint={t("load.startHint")} style={[st.locked, { backgroundColor: p.line }]}>
              <Truck size={20} strokeWidth={1.5} color={p.text2} />
              <Text style={[st.lockedText, { color: p.text2 }]}>{t("hv.load.startLeft", { count: list.length - done })}</Text>
            </View>
          </>
        )}
      </View>
    </KeyboardAvoidingView>
  );
}

const st = StyleSheet.create({
  center: { flex: 1, alignItems: "center", justifyContent: "center" },
  top: { paddingHorizontal: 16, paddingTop: 12 },
  bar: { height: 8, borderRadius: 4, overflow: "hidden" },
  barFill: { height: "100%", borderRadius: 4 },
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  rowCard: { paddingHorizontal: 12, paddingVertical: 10 },
  row: { flexDirection: "row", alignItems: "center", gap: 8 },
  seq: { width: 26, fontFamily: font.semibold, fontSize: 15 },
  name: { fontFamily: font.semibold, fontSize: 15, lineHeight: 20 },
  box: { width: 48, height: 48, borderRadius: 12, alignItems: "center", justifyContent: "center" },
  boxWait: { borderWidth: 1.5 },
  diffLink: { alignSelf: "flex-start", minHeight: 36, justifyContent: "center", marginTop: 2 },
  diffText: { fontFamily: font.medium, fontSize: 12 },
  input: { flexDirection: "row", alignItems: "center", gap: 8, height: 52, borderWidth: 1, borderRadius: 12, paddingHorizontal: 14 },
  field: { flex: 1, fontFamily: font.semibold, fontSize: 20 },
  reason: { minHeight: 44, borderWidth: 1, borderRadius: 12, paddingHorizontal: 12, fontFamily: font.regular, fontSize: 15 },
  link: { alignSelf: "center", minHeight: 40, justifyContent: "center" },
  footer: { borderTopWidth: 1, paddingHorizontal: 16, paddingTop: 10, gap: 8 },
  locked: { flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 8, minHeight: 54, borderRadius: 14, paddingHorizontal: 16 },
  lockedText: { fontFamily: font.semibold, fontSize: 16 },
});
