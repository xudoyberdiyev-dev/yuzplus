import { useState, type ReactNode } from "react";
import { ActivityIndicator, KeyboardAvoidingView, Linking, Modal, Platform, Pressable, ScrollView, StyleSheet, Text, View } from "react-native";
import { router, useLocalSearchParams } from "expo-router";
import * as ImagePicker from "expo-image-picker";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Camera, Check, ChevronRight, CircleCheck, CircleX, PenLine, Phone, PieChart, TriangleAlert } from "lucide-react-native";
import { useT } from "../i18n";
import { ApiError } from "../lib/api";
import { formatTiyinAuto, toTiyin } from "../lib/format";
import { enqueue, isNetworkError, sendOutcome } from "../lib/queue";
import { SessionGoneError } from "../lib/owned-list";
import { recordPoint } from "../lib/location";
import { loadTrip } from "../lib/trip-source";
import { formatQty } from "../lib/qty";
import { deliver, requestDebt, stopLinesScaled, uploadPhoto } from "../lib/trips";
import { stops, telUri, type TripStop } from "../lib/trip-view";
import { debtApproval, defaultPay, payStepView, planPayment, type PayInput } from "../lib/pay-view";
import { useAsync } from "../lib/use-async";
import { OutcomeV2 } from "./outcome-v2";
import { PaymentV2 } from "./payment-v2";
import { SignatureSheet } from "./signature-sheet";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { StateError, StateLoading, StateScreen } from "./states-v2";
import { Btn, Card, Header, v2text } from "./v2";

// HV-5 (1-qism): «Manzil» v2 — 4 qadam (dizayn: 07 Manzil). Faqat «Yangi imkoniyatlar» yoqilganda.
// Mantiq eski bekat ekrani bilan bir xil: rasm majburiy, toʻlov (HD2), imzo ixtiyoriy, Yetkazildi / Qisman / Yetkazilmadi.
// «Toʻlov» oynasi — PaymentV2 (HV-5 2-qism); «Qisman»/«Yetkazilmadi» — OutcomeV2 (HV-5 3-qism).

export function StopV2() {
  const { t } = useT();
  const { p } = useTheme();
  const insets = useSafeAreaInsets();
  const { id } = useLocalSearchParams<{ id: string }>();
  const trip = useAsync(loadTrip);
  const [pay, setPay] = useState<PayInput | null>(null);
  const [receipt, setReceipt] = useState(false);
  const [busy, setBusy] = useState<"photo" | "deliver" | "ask" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [sheet, setSheet] = useState<"partial" | "undelivered" | null>(null);
  const [signing, setSigning] = useState(false);
  const [payOpen, setPayOpen] = useState(false);
  const [linesOpen, setLinesOpen] = useState(false);

  if (trip.loading && trip.data === undefined)
    return (
      <StateScreen>
        <StateLoading label={t("hv.load.loading")} />
      </StateScreen>
    );
  if (trip.error && trip.data === undefined)
    return (
      <View style={{ flex: 1, backgroundColor: p.bg }}>
        <Header title={t("hv.stop.title")} back />
        <View style={st.body}>
          <StateError retry={() => void trip.reload()} />
        </View>
      </View>
    );
  const data = trip.data;
  const stop: TripStop | undefined = data?.stops.find((s) => String(s.id) === id);
  if (!data || !stop || data.status !== "IN_TRANSIT" || stop.outcome)
    return (
      <View style={{ flex: 1, backgroundColor: p.bg }}>
        <Header title={t("hv.stop.title")} back={() => router.replace("/home")} />
        <View style={st.body}>
          <Card style={{ gap: 10 }}>
            <Text style={[v2text.body, { color: p.text }]}>{t("stop.notFound")}</Text>
            <Btn label={t("stop.back")} variant="secondary" onPress={() => router.replace("/home")} />
          </Card>
        </View>
      </View>
    );

  const tripId = data.id;
  const due = toTiyin(stop.total);
  const value = pay ?? defaultPay(stop.paymentType);
  const plan = planPayment(due, value);
  const approval = debtApproval(stop.paymentType, value.mode, stop.debtRequest);
  const blocked = plan.error !== null || approval === "ask" || approval === "pending" || approval === "rejected";
  const payView = payStepView(plan);
  const hasPhoto = stop.photos > 0;
  const tel = telUri(stop.phone);
  const total = stops(data).length;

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

  const payLabel = t(
    payView.label === "cash"
      ? "hv.stop.payCash"
      : payView.label === "online"
        ? "hv.stop.payOnline"
        : payView.label === "mixed"
          ? "hv.stop.payMixed"
          : payView.label === "debt"
            ? "hv.stop.payDebt"
            : "hv.stop.payCheck",
  );
  const payAmount = payView.label === "check" ? "—" : formatTiyinAuto(payView.amount);
  const errorCard = error ? (
    <Card style={{ backgroundColor: p.dangerBg, borderColor: p.dangerBg }}>
      <Text accessibilityRole="alert" style={[v2text.body, { color: p.danger, fontSize: 14 }]}>
        {error}
      </Text>
    </Card>
  ) : null;
  return (
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: p.bg }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <Header
        title={stop.customer}
        sub={[t("stop.head", { seq: stop.seq, total, order: stop.orderNumber }), stop.address].filter(Boolean).join(" · ")}
        back
        right={
          tel ? (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={t("route.call")}
              onPress={() => void Linking.openURL(tel)}
              style={(s) => [st.call, { backgroundColor: p.primary }, s.pressed && { opacity: 0.8 }]}
            >
              <Phone size={20} strokeWidth={1.5} color={p.headText} />
            </Pressable>
          ) : null
        }
      />
      <ScrollView contentContainerStyle={st.body} keyboardShouldPersistTaps="handled">
        <Step n={1} title={t("hv.stop.goods")} done>
          <View style={st.between}>
            <Text style={[v2text.lab, { color: p.text2, flex: 1 }]}>{t("hv.stop.goodsSub", { boxes: stop.places, lines: stop.lines })}</Text>
            <Pressable accessibilityRole="button" onPress={() => setLinesOpen(true)} hitSlop={6} style={st.link}>
              <Text style={[st.linkText, { color: p.softText }]}>{t("hv.stop.contents")}</Text>
              <ChevronRight size={16} strokeWidth={1.5} color={p.softText} />
            </Pressable>
          </View>
        </Step>

        <Step n={2} title={t("stop.photo")} done={hasPhoto}>
          <View style={[st.row, { gap: 10 }]}>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={t("stop.photoAdd")}
              onPress={() => void takePhoto()}
              disabled={busy !== null}
              style={(s) => [st.shot, { borderColor: p.accent }, (s.pressed || busy !== null) && { opacity: 0.6 }]}
            >
              {busy === "photo" ? <ActivityIndicator color={p.softText} /> : <Camera size={22} strokeWidth={1.5} color={p.softText} />}
            </Pressable>
            <Text style={[v2text.lab, { color: hasPhoto ? p.text2 : p.warn, flex: 1 }]}>
              {busy === "photo" ? t("stop.uploading") : hasPhoto ? t("hv.stop.photoCount", { count: stop.photos }) : t("stop.photoNone")}
            </Text>
          </View>
        </Step>

        <Step n={3} title={t("hv.stop.pay")} done={pay !== null && !blocked}>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`${payLabel} ${payAmount} — ${t("hv.stop.payEnter")}`}
            onPress={() => setPayOpen(true)}
            style={(s) => [st.payRow, { backgroundColor: p.bg }, s.pressed && { opacity: 0.8 }]}
          >
            <View style={{ flex: 1 }}>
              <Text style={[v2text.lab, { color: p.text2 }]}>{payLabel}</Text>
              <Text style={[st.amount, { color: p.text }]}>{payAmount}</Text>
              {blocked && payView.label !== "check" ? (
                <View style={[st.row, { gap: 4, marginTop: 2 }]}>
                  <TriangleAlert size={14} strokeWidth={1.5} color={p.warn} />
                  <Text style={[v2text.lab, { color: p.warn }]}>{t("hv.stop.payCheck")}</Text>
                </View>
              ) : null}
            </View>
            <Text style={[st.linkText, { color: p.softText, fontSize: 14 }]}>{t("hv.stop.payEnter")}</Text>
            <ChevronRight size={18} strokeWidth={1.5} color={p.softText} />
          </Pressable>
        </Step>

        <Step n={4} title={t("stop.signature")} done={stop.signed}>
          <View style={st.between}>
            <Text style={[v2text.lab, { color: p.text2, flex: 1 }]}>{stop.signed ? t("stop.signDone") : t("hv.stop.signHint")}</Text>
            {stop.signed ? null : (
              <Btn label={t("hv.stop.sign")} icon={PenLine} variant="secondary" disabled={busy !== null} onPress={() => setSigning(true)} style={st.signBtn} />
            )}
          </View>
        </Step>

        {payOpen ? null : errorCard}
      </ScrollView>
      <View style={[st.footer, { backgroundColor: p.card, borderTopColor: p.line, paddingBottom: insets.bottom + 16 }]}>
        <Btn
          label={t("stop.delivered")}
          icon={CircleCheck}
          loading={busy === "deliver"}
          disabled={!hasPhoto || blocked || busy !== null}
          onPress={() => void markDelivered()}
        />
        <View style={[st.row, { gap: 8 }]}>
          <OutcomeBtn label={t("stop.partial")} icon={<PieChart size={18} strokeWidth={1.5} color={p.warn} />} color={p.warn} disabled={busy !== null} onPress={() => setSheet("partial")} />
          <OutcomeBtn label={t("stop.undelivered")} icon={<CircleX size={18} strokeWidth={1.5} color={p.danger} />} color={p.danger} disabled={busy !== null} onPress={() => setSheet("undelivered")} />
        </View>
      </View>

      {payOpen ? (
        <Modal animationType="slide" onRequestClose={() => setPayOpen(false)}>
          <KeyboardAvoidingView style={{ flex: 1, backgroundColor: p.bg }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
            <Header title={t("hv.stop.pay")} sub={t("hv.stop.paySub", { customer: stop.customer, amount: formatTiyinAuto(due) })} back={() => setPayOpen(false)} statusBar={false} />
            <ScrollView contentContainerStyle={st.body} keyboardShouldPersistTaps="handled">
              <PaymentV2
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
              {errorCard}
            </ScrollView>
            <View style={[st.footer, { backgroundColor: p.card, borderTopColor: p.line, paddingBottom: insets.bottom + 16 }]}>
              <Btn
                label={t("hv.stop.paySave")}
                icon={Check} onPress={() => {
                  setPay(value);
                  setPayOpen(false);
                }}
              />
            </View>
          </KeyboardAvoidingView>
        </Modal>
      ) : null}

      {linesOpen ? <LinesModal tripId={tripId} stop={stop} onClose={() => setLinesOpen(false)} /> : null}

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
        <OutcomeV2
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

/** Qadam kartasi: raqam yoki ✓ belgisi + sarlavha, ostida mazmun. */
function Step({ n, title, done, children }: { n: number; title: string; done?: boolean; children: ReactNode }) {
  const { p } = useTheme();
  const { t } = useT();
  return (
    <Card style={{ padding: 12 }}>
      <View style={[st.row, { marginBottom: 8 }]}>
        <View
          accessible
          accessibilityLabel={done ? t("hv.stop.stepDone", { n }) : t("hv.stop.step", { n })}
          style={[st.badge, { backgroundColor: done ? p.okBg : p.soft }]}
        >
          {done ? <Check size={16} strokeWidth={1.5} color={p.ok} /> : <Text style={[st.badgeText, { color: p.softText }]}>{n}</Text>}
        </View>
        <Text accessibilityRole="header" style={[st.stepTitle, { color: p.text }]}>
          {title}
        </Text>
      </View>
      {children}
    </Card>
  );
}

function OutcomeBtn({ label, icon, color, disabled, onPress }: { label: string; icon: ReactNode; color: string; disabled: boolean; onPress: () => void }) {
  const { p } = useTheme();
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      style={(s) => [st.outcome, { backgroundColor: p.card, borderColor: p.line }, (disabled || s.pressed) && { opacity: 0.6 }]}
    >
      {icon}
      <Text style={[st.outcomeText, { color }]}>{label}</Text>
    </Pressable>
  );
}

/** «Tarkibi»: buyurtma qatorlari (mahsulot, miqdor × narx). */
function LinesModal({ tripId, stop, onClose }: { tripId: number; stop: TripStop; onClose: () => void }) {
  const { t } = useT();
  const { p } = useTheme();
  const lines = useAsync(() => stopLinesScaled(tripId, stop.id));
  return (
    <Modal animationType="slide" onRequestClose={onClose}>
      <View style={{ flex: 1, backgroundColor: p.bg }}>
        <Header title={t("hv.stop.contents")} sub={`${stop.customer} · ${stop.orderNumber}`} back={onClose} statusBar={false} />
        <ScrollView contentContainerStyle={st.body}>
          {lines.loading && lines.data === undefined ? (
            <StateLoading label={t("hv.state.linesLoading")} />
          ) : lines.error && lines.data === undefined ? (
            <StateError retry={() => void lines.reload()} />
          ) : (
            (lines.data ?? []).map((l) => (
              <Card key={l.id} style={st.lineCard}>
                <Text style={[v2text.strong, { color: p.text, fontSize: 14 }]}>{l.product}</Text>
                <Text style={[v2text.lab, { color: p.text2 }]}>
                  {l.scale > 0
                    ? t("hv.stop.lineSubFrac", { qty: formatQty(l.qty, l.scale), unit: l.unit ?? "", price: formatTiyinAuto(toTiyin(l.price)), batch: l.batch })
                    : t("hv.stop.lineSub", { qty: l.qty, price: formatTiyinAuto(toTiyin(l.price)), batch: l.batch })}
                </Text>
              </Card>
            ))
          )}
        </ScrollView>
      </View>
    </Modal>
  );
}

const st = StyleSheet.create({
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  row: { flexDirection: "row", alignItems: "center", gap: 8 },
  between: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 8 },
  call: { width: 44, height: 44, borderRadius: 12, alignItems: "center", justifyContent: "center" },
  badge: { width: 26, height: 26, borderRadius: 13, alignItems: "center", justifyContent: "center" },
  badgeText: { fontFamily: font.semibold, fontSize: 13 },
  stepTitle: { flex: 1, fontFamily: font.semibold, fontSize: 15 },
  link: { flexDirection: "row", alignItems: "center", gap: 2, minHeight: 44 },
  linkText: { fontFamily: font.semibold, fontSize: 13 },
  shot: { width: 64, height: 64, borderRadius: 10, borderWidth: 1.5, borderStyle: "dashed", alignItems: "center", justifyContent: "center" },
  payRow: { flexDirection: "row", alignItems: "center", gap: 4, borderRadius: 10, paddingHorizontal: 12, paddingVertical: 10, minHeight: 48 },
  amount: { fontFamily: font.semibold, fontSize: 17, lineHeight: 22 },
  signBtn: { minHeight: 44, paddingHorizontal: 12 },
  footer: { borderTopWidth: 1, paddingHorizontal: 16, paddingTop: 10, gap: 8 },
  outcome: { flex: 1, flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 6, minHeight: 48, borderRadius: 12, borderWidth: 1 },
  outcomeText: { fontFamily: font.semibold, fontSize: 14 },
  lineCard: { paddingVertical: 10, gap: 2 },
});
