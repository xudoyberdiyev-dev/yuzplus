import { useState } from "react";
import { KeyboardAvoidingView, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
import { Redirect, router } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Check, CheckCheck, Package, Truck } from "lucide-react-native";
import { useT } from "../i18n";
import { ApiError } from "../lib/api";
import { acceptLoad, loadAll, myTrip, startTrip } from "../lib/trips";
import { allLoaded, loadedCount, stops, type TripStop } from "../lib/trip-view";
import { useAsync } from "../lib/use-async";
import { Card, Chip, ErrorState, Loading, Notice, StatusIcons, mono } from "../ui/blocks";
import { Button } from "../ui/parts";
import { Progress } from "../ui/trip-parts";
import { color, font, radius, space, text } from "../ui/theme";
import { useTheme } from "../ui/theme-context";
import { LoadV2 } from "../ui/load-v2";

/**
 * Yuklash (HD1, egasi 01.12.2026): har buyurtmada hujjatdagi joylar soni — haydovchi ✓ bosadi; «Hammasi toʻgʻri» hammasini belgilaydi;
 * son faqat farq boʻlsa yoziladi («Farq bor» → son va sabab). Hammasi ✓ boʻlgach — «Reysni boshlash».
 */
/** HV-4: «Yangi imkoniyatlar» yoqilgan boʻlsa — v2 koʻrinish, aks holda eski ekran oʻzgarishsiz. */
export default function Load() {
  const { newUi } = useTheme();
  return newUi ? <LoadV2 /> : <LoadV1 />;
}

function LoadV1() {
  const { t } = useT();
  const insets = useSafeAreaInsets();
  const trip = useAsync(myTrip);
  const [counts, setCounts] = useState<Record<number, string>>({});
  const [reasons, setReasons] = useState<Record<number, string>>({});
  const [diffOpen, setDiffOpen] = useState<number | null>(null);
  const [busy, setBusy] = useState<number | "start" | "all" | null>(null);
  const [error, setError] = useState<string | null>(null);

  if (trip.loading && trip.data === undefined) return <Loading />;
  if (trip.error && trip.data === undefined)
    return (
      <View style={{ flex: 1, padding: space.lg, justifyContent: "center" }}>
        <ErrorState message={t("common.loadError")} retry={() => void trip.reload()} retryLabel={t("common.retry")} />
      </View>
    );
  const data = trip.data;
  if (!data || data.status !== "PLANNED") return <Redirect href="/home" />;

  function failure(e: unknown) {
    setError(e instanceof ApiError && e.problem.status > 0 && e.problem.detail ? e.problem.detail : t("common.saveError"));
  }

  async function accept(stop: TripStop, withDiff: boolean) {
    if (!data) return;
    const places = withDiff ? Number(counts[stop.id] ?? "") : null;
    const reason = withDiff ? (reasons[stop.id] ?? "").trim() : null;
    if (withDiff && (places === null || !Number.isInteger(places) || places < 0 || !reason)) return;
    setBusy(stop.id);
    setError(null);
    try {
      trip.set(await acceptLoad(data.id, stop.id, places, reason));
      setDiffOpen(null);
    } catch (e) {
      failure(e);
    } finally {
      setBusy(null);
    }
  }

  async function acceptAll() {
    if (!data) return;
    setBusy("all");
    setError(null);
    try {
      await loadAll(data.id);
      await trip.reload();
    } catch (e) {
      failure(e);
    } finally {
      setBusy(null);
    }
  }

  async function start() {
    if (!data) return;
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
  const ready = allLoaded(data);
  return (
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: color.background }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <View style={[styles.header, { paddingTop: insets.top + 16 }]}>
        <Text style={[mono, { color: color.textSecondary, fontSize: 12 }]}>{data.number}</Text>
        <Text style={text.title}>{t("load.title", { count: list.length })}</Text>
        <View style={{ flexDirection: "row", alignItems: "center", gap: 10, marginTop: 6 }}>
          <View style={{ flex: 1 }}>
            <Progress value={loadedCount(data)} total={list.length} />
          </View>
          <Text style={[text.caption, { fontSize: 13 }]} accessibilityLabel={t("load.progress", { done: loadedCount(data), total: list.length })}>
            {loadedCount(data)} / {list.length}
          </Text>
        </View>
      </View>
      <ScrollView contentContainerStyle={styles.body} keyboardShouldPersistTaps="handled">
        {list.map((stop) => {
          const title = `${stop.seq} · ${stop.customer}`;
          if (stop.loadedAt)
            return (
              <Card key={stop.id} accent="done" style={styles.rowCard}>
                <View style={{ flex: 1 }}>
                  <Text style={text.bodyStrong}>{title}</Text>
                  <Text style={[text.caption, { fontSize: 13 }]}>
                    {stop.orderNumber} · {t("load.boxes", { count: stop.places })}
                  </Text>
                  {stop.loadedPlaces != null ? (
                    <Text style={[text.caption, { fontSize: 13, color: color.warning }]}>
                      {t("load.diffSaved", { count: stop.loadedPlaces, reason: stop.loadNote ?? "" })}
                    </Text>
                  ) : null}
                </View>
                <Chip
                  label={stop.loadedPlaces != null ? t("load.diffChip") : t("load.accepted")}
                  tone={stop.loadedPlaces != null ? "warning" : "success"}
                  icon={stop.loadedPlaces != null ? StatusIcons.warn : StatusIcons.done}
                />
              </Card>
            );
          const open = diffOpen === stop.id;
          const raw = counts[stop.id] ?? "";
          const n = Number(raw);
          const entered = raw !== "" && Number.isInteger(n) && n >= 0 && n !== stop.places;
          const reason = (reasons[stop.id] ?? "").trim();
          return (
            <Card key={stop.id} accent="active">
              <View style={styles.rowCard}>
                <View style={{ flex: 1 }}>
                  <Text style={text.bodyStrong}>{title}</Text>
                  <Text style={[text.caption, { fontSize: 13 }]}>
                    {stop.orderNumber} · {t("load.docBoxes", { count: stop.places })}
                  </Text>
                </View>
                <Pressable
                  accessibilityRole="checkbox"
                  accessibilityState={{ checked: false, disabled: busy !== null }}
                  accessibilityLabel={t("load.check", { customer: stop.customer })}
                  onPress={() => void accept(stop, false)}
                  disabled={busy !== null}
                  hitSlop={8}
                  style={styles.check}
                >
                  {busy === stop.id ? <Text style={text.caption}>…</Text> : <Check size={22} strokeWidth={1.5} color={color.primaryButton} />}
                </Pressable>
              </View>
              {open ? (
                <View style={{ gap: space.sm }}>
                  <Text style={text.label} nativeID={`cnt-${stop.id}`}>
                    {t("load.counted")}
                  </Text>
                  <View style={[styles.input, entered && { borderColor: color.warning }]}>
                    <TextInput
                      accessibilityLabelledBy={`cnt-${stop.id}`}
                      value={raw}
                      onChangeText={(v) => setCounts({ ...counts, [stop.id]: v.replace(/\D/g, "").slice(0, 4) })}
                      keyboardType="number-pad"
                      style={styles.field}
                    />
                    {entered ? (
                      <Chip label={t("load.diff", { diff: n - stop.places > 0 ? `+${n - stop.places}` : String(n - stop.places) })} tone="warning" icon={StatusIcons.warn} />
                    ) : null}
                  </View>
                  <TextInput
                    accessibilityLabel={t("load.reason")}
                    placeholder={t("load.reason")}
                    placeholderTextColor={color.textDisabled}
                    value={reasons[stop.id] ?? ""}
                    onChangeText={(v) => setReasons({ ...reasons, [stop.id]: v.slice(0, 300) })}
                    style={styles.reason}
                  />
                  <Button
                    label={t("load.accept")}
                    icon={Package}
                    variant="secondary"
                    loading={busy === stop.id}
                    disabled={!entered || !reason || busy !== null}
                    onPress={() => void accept(stop, true)}
                  />
                </View>
              ) : (
                <Pressable accessibilityRole="button" onPress={() => setDiffOpen(stop.id)} disabled={busy !== null} hitSlop={6}>
                  <Text style={[text.label, { color: color.warning }]}>{t("load.diffOpen")}</Text>
                </Pressable>
              )}
            </Card>
          );
        })}
        {error ? <Notice>{error}</Notice> : <Notice>{t("load.hint")}</Notice>}
      </ScrollView>
      <View style={[styles.footer, { paddingBottom: insets.bottom + 16 }]}>
        <Pressable accessibilityRole="button" onPress={() => router.push(`/expenses?trip=${data.id}`)} hitSlop={8}>
          <Text style={[text.label, { textAlign: "center", color: color.primaryButton }]}>{t("exp.title")}</Text>
        </Pressable>
        {ready ? (
          <Button label={t("load.start")} icon={Truck} disabled={busy !== null} loading={busy === "start"} onPress={() => void start()} />
        ) : (
          <>
            <Text style={[text.caption, { textAlign: "center", fontSize: 13 }]}>{t("load.startHint")}</Text>
            <Button label={t("load.allOk")} icon={CheckCheck} disabled={busy !== null} loading={busy === "all"} onPress={() => void acceptAll()} />
          </>
        )}
      </View>
    </KeyboardAvoidingView>
  );
}

const styles = StyleSheet.create({
  header: { backgroundColor: color.surface, borderBottomWidth: 1, borderBottomColor: color.border, paddingHorizontal: 20, paddingBottom: 14, gap: 2 },
  body: { padding: space.lg, gap: space.md, paddingBottom: 24 },
  rowCard: { flexDirection: "row", alignItems: "center", gap: 10 },
  input: {
    flexDirection: "row",
    alignItems: "center",
    gap: 8,
    height: 52,
    borderWidth: 1,
    borderColor: color.primary,
    borderRadius: radius.control,
    paddingHorizontal: 14,
    backgroundColor: color.surface,
  },
  field: { flex: 1, fontFamily: font.semibold, fontSize: 20, color: color.textPrimary },
  check: {
    width: 48,
    height: 48,
    borderRadius: 24,
    borderWidth: 1.5,
    borderColor: color.primaryButton,
    alignItems: "center",
    justifyContent: "center",
    backgroundColor: color.surface,
  },
  reason: {
    minHeight: 44,
    borderWidth: 1,
    borderColor: color.border,
    borderRadius: radius.control,
    paddingHorizontal: 12,
    fontFamily: font.regular,
    fontSize: 15,
    color: color.textPrimary,
    backgroundColor: color.surface,
  },
  footer: { backgroundColor: color.surface, borderTopWidth: 1, borderTopColor: color.border, padding: space.lg, gap: 10 },
});
