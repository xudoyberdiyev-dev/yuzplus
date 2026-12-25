import { useState } from "react";
import { KeyboardAvoidingView, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
import { router, useLocalSearchParams } from "expo-router";
import * as ImagePicker from "expo-image-picker";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Camera, Check, CheckCircle2, ChevronLeft, Signature } from "lucide-react-native";
import { useT } from "../../i18n";
import { ApiError } from "../../lib/api";
import { toTiyin } from "../../lib/format";
import { enqueue, isNetworkError, sendOutcome } from "../../lib/queue";
import { SessionGoneError } from "../../lib/owned-list";
import { recordPoint } from "../../lib/location";
import { loadTrip } from "../../lib/trip-source";
import { deliver, requestDebt, uploadPhoto } from "../../lib/trips";
import { stops, type TripStop } from "../../lib/trip-view";
import { debtApproval, defaultPay, planPayment, type PayInput } from "../../lib/pay-view";
import { useAsync } from "../../lib/use-async";
import { Card, ErrorState, Loading, Notice, mono } from "../../ui/blocks";
import { Button } from "../../ui/parts";
import { OutcomeSheet } from "../../ui/outcome-sheet";
import { PaymentCard } from "../../ui/payment-card";
import { SignatureSheet } from "../../ui/signature-sheet";
import { color, font, radius, space, text } from "../../ui/theme";
import { useTheme } from "../../ui/theme-context";
import { StopV2 } from "../../ui/stop-v2";

/** Bekatda (dizayn «Bekatda — yetkazish»): rasm (majburiy), toʻlov (HD2: toʻliq / qisman / qarzga; naqd / online / aralash), Yetkazildi / Qisman / Yetkazilmadi. */
/** HV-5: «Yangi imkoniyatlar» yoqilgan boʻlsa — v2 «Manzil» (4 qadam), aks holda eski ekran oʻzgarishsiz. */
export default function Stop() {
  const { newUi } = useTheme();
  return newUi ? <StopV2 /> : <StopV1 />;
}

function StopV1() {
  const { t } = useT();
  const insets = useSafeAreaInsets();
  const { id } = useLocalSearchParams<{ id: string }>();
  const trip = useAsync(loadTrip);
  const [pay, setPay] = useState<PayInput | null>(null);
  const [receipt, setReceipt] = useState(false);
  const [busy, setBusy] = useState<"photo" | "deliver" | "ask" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [sheet, setSheet] = useState<"partial" | "undelivered" | null>(null);
  const [signing, setSigning] = useState(false);

  if (trip.loading && trip.data === undefined) return <Loading />;
  if (trip.error && trip.data === undefined)
    return (
      <View style={{ flex: 1, padding: space.lg, justifyContent: "center" }}>
        <ErrorState message={t("common.loadError")} retry={() => void trip.reload()} retryLabel={t("common.retry")} />
      </View>
    );
  const data = trip.data;
  const stop: TripStop | undefined = data?.stops.find((s) => String(s.id) === id);
  if (!data || !stop || data.status !== "IN_TRANSIT" || stop.outcome) {
    return (
      <View style={{ flex: 1, padding: space.lg, paddingTop: insets.top + 40, gap: space.md }}>
        <Notice tone="info">{t("stop.notFound")}</Notice>
        <Button label={t("stop.back")} variant="secondary" onPress={() => router.replace("/home")} />
      </View>
    );
  }
  const tripId = data.id;
  const due = toTiyin(stop.total);
  const value = pay ?? defaultPay(stop.paymentType);
  const plan = planPayment(due, value);
  const approval = debtApproval(stop.paymentType, value.mode, stop.debtRequest);
  const blocked = plan.error !== null || approval === "ask" || approval === "pending" || approval === "rejected";

  function failure(e: unknown) {
    if (e instanceof SessionGoneError) return setError(t("common.sessionGone"));
    setError(e instanceof ApiError && e.problem.status > 0 && e.problem.detail ? e.problem.detail : t("common.saveError"));
  }

  async function takePhoto(isReceipt = false) {
    setError(null);
    const perm = await ImagePicker.requestCameraPermissionsAsync();
    if (!perm.granted) return setError(t("stop.cameraDenied"));
    const shot = await ImagePicker.launchCameraAsync({ mediaTypes: ["images"], quality: 0.6, exif: false });
    const asset = shot.canceled ? null : shot.assets[0];
    if (!asset) return;
    setBusy("photo");
    try {
      await uploadPhoto(tripId, stop!.id, asset.uri, false, isReceipt);
      if (isReceipt) setReceipt(true);
      await trip.reload();
    } catch (e) {
      if (isNetworkError(e)) {
        // Internet yoʻq — rasm navbatga, keyin oʻzi yuboriladi
        try {
          await enqueue({ kind: "photo", tripId, stopId: stop!.id, uri: asset.uri, signature: false, receipt: isReceipt });
          if (isReceipt) setReceipt(true);
          await trip.reload();
        } catch (e2) {
          failure(e2);
        }
      } else failure(e);
    } finally {
      setBusy(null);
    }
  }

  async function askDebt() {
    setBusy("ask");
    setError(null);
    try {
      await requestDebt(tripId, stop!.id, null);
      await trip.reload();
    } catch (e) {
      failure(e);
    } finally {
      setBusy(null);
    }
  }

  async function markDelivered() {
    setBusy("deliver");
    setError(null);
    void recordPoint(tripId, stop!.id, "DELIVERED");
    const body = plan.body;
    try {
      // EQ3: rasm hali navbatda boʻlsa — natija ham navbatga, rasmdan keyin yuboriladi
      await sendOutcome({ kind: "deliver", tripId, stopId: stop!.id, ...body }, () => deliver(tripId, stop!.id, body));
      router.replace("/home");
    } catch (e) {
      failure(e);
      setBusy(null);
    }
  }

  const total = stops(data).length;
  const hasPhoto = stop.photos > 0;
  return (
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: color.background }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <View style={[styles.header, { paddingTop: insets.top + 12 }]}>
        <Pressable accessibilityRole="button" accessibilityLabel={t("stop.back")} onPress={() => router.back()} hitSlop={12} style={styles.back}>
          <ChevronLeft size={24} strokeWidth={1.5} color={color.textPrimary} />
        </Pressable>
        <View style={{ flex: 1 }}>
          <Text style={[mono, { color: color.textSecondary, fontSize: 12 }]}>{t("stop.head", { seq: stop.seq, total, order: stop.orderNumber })}</Text>
          <Text style={text.title} numberOfLines={1}>
            {stop.customer}
          </Text>
        </View>
      </View>
      <ScrollView contentContainerStyle={styles.body} keyboardShouldPersistTaps="handled">
        <Pressable accessibilityRole="button" accessibilityLabel={t("stop.photoAdd")} onPress={() => void takePhoto()} disabled={busy !== null}>
          <Card style={[styles.task, hasPhoto && { borderColor: color.successBorder }]}>
            <View style={[styles.taskIcon, { backgroundColor: hasPhoto ? color.success : color.divider }]}>
              {hasPhoto ? <Check size={18} strokeWidth={2} color={color.textOnDark} /> : <Camera size={18} strokeWidth={1.5} color={color.textSecondary} />}
            </View>
            <View style={{ flex: 1 }}>
              <Text style={text.bodyStrong}>{t("stop.photo")}</Text>
              <Text style={[text.caption, { fontSize: 13 }]}>
                {busy === "photo" ? t("stop.uploading") : hasPhoto ? t("stop.photoCount", { count: stop.photos }) : t("stop.photoNone")}
              </Text>
            </View>
            <Camera size={20} strokeWidth={1.5} color={color.textSecondary} />
          </Card>
        </Pressable>

        <Pressable accessibilityRole="button" accessibilityLabel={t("stop.signature")} onPress={() => setSigning(true)} disabled={busy !== null || stop.signed}>
          <Card style={[styles.task, stop.signed && { borderColor: color.successBorder }]}>
            <View style={[styles.taskIcon, { backgroundColor: stop.signed ? color.success : color.divider }]}>
              {stop.signed ? <Check size={18} strokeWidth={2} color={color.textOnDark} /> : <Signature size={18} strokeWidth={1.5} color={color.textSecondary} />}
            </View>
            <View style={{ flex: 1 }}>
              <Text style={text.bodyStrong}>{t("stop.signature")}</Text>
              <Text style={[text.caption, { fontSize: 13 }]}>{stop.signed ? t("stop.signDone") : t("stop.signNone")}</Text>
            </View>
            <Signature size={20} strokeWidth={1.5} color={color.textSecondary} />
          </Card>
        </Pressable>

        <PaymentCard
          due={due}
          paymentType={stop.paymentType}
          debtRequest={stop.debtRequest}
          value={value}
          plan={plan}
          onChange={setPay}
          receipt={receipt}
          onReceipt={() => void takePhoto(true)}
          onAskDebt={() => void askDebt()}
          onRefresh={() => void trip.reload()}
          busy={busy !== null}
        />
        {error ? <Notice>{error}</Notice> : null}
      </ScrollView>
      <View style={[styles.footer, { paddingBottom: insets.bottom + 16 }]}>
        <Button
          label={t("stop.delivered")}
          icon={CheckCircle2}
          loading={busy === "deliver"}
          disabled={!hasPhoto || blocked || busy !== null}
          onPress={() => void markDelivered()}
        />
        <View style={{ flexDirection: "row", gap: space.sm }}>
          <Pressable accessibilityRole="button" onPress={() => setSheet("partial")} disabled={busy !== null} style={styles.secondary}>
            <Text style={[styles.secondaryText, { color: color.warning }]}>{t("stop.partial")}</Text>
          </Pressable>
          <Pressable accessibilityRole="button" onPress={() => setSheet("undelivered")} disabled={busy !== null} style={styles.secondary}>
            <Text style={[styles.secondaryText, { color: color.danger }]}>{t("stop.undelivered")}</Text>
          </Pressable>
        </View>
      </View>
      {signing ? (
        <SignatureSheet
          onClose={() => setSigning(false)}
          onSave={async (uri) => {
            setError(null);
            try {
              await uploadPhoto(tripId, stop.id, uri, true);
              setSigning(false);
              await trip.reload();
            } catch (e) {
              setSigning(false);
              if (isNetworkError(e)) {
                try {
                  await enqueue({ kind: "photo", tripId, stopId: stop.id, uri, signature: true });
                  await trip.reload();
                } catch (e2) {
                  failure(e2);
                }
              } else failure(e);
            }
          }}
        />
      ) : null}
      {sheet ? (
        <OutcomeSheet
          tripId={tripId}
          stop={stop}
          initialTab={sheet}
          onReload={() => void trip.reload()}
          onReceipt={() => void takePhoto(true)}
          receipt={receipt}
          onClose={() => setSheet(null)}
          onDone={() => {
            setSheet(null);
            router.replace("/home");
          }}
        />
      ) : null}
    </KeyboardAvoidingView>
  );
}

const styles = StyleSheet.create({
  header: {
    backgroundColor: color.surface,
    borderBottomWidth: 1,
    borderBottomColor: color.border,
    paddingHorizontal: 12,
    paddingBottom: 12,
    flexDirection: "row",
    alignItems: "center",
    gap: 6,
  },
  back: { width: 44, height: 44, alignItems: "center", justifyContent: "center" },
  body: { padding: space.lg, gap: space.md, paddingBottom: 24 },
  task: { flexDirection: "row", alignItems: "center", gap: 12 },
  taskIcon: { width: 30, height: 30, borderRadius: 15, alignItems: "center", justifyContent: "center" },
  spread: { flexDirection: "row", justifyContent: "space-between", alignItems: "center" },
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
  footer: { backgroundColor: color.surface, borderTopWidth: 1, borderTopColor: color.border, padding: space.lg, gap: 10 },
  secondary: {
    flex: 1,
    height: 44,
    borderRadius: radius.control,
    borderWidth: 1,
    borderColor: color.border,
    backgroundColor: color.surface,
    alignItems: "center",
    justifyContent: "center",
  },
  secondaryText: { fontFamily: font.semibold, fontSize: 15 },
});
