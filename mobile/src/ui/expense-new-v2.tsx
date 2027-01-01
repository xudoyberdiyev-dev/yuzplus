import { useState } from "react";
import { Image, KeyboardAvoidingView, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
import { router } from "expo-router";
import * as Crypto from "expo-crypto";
import * as ImagePicker from "expo-image-picker";
import { Camera, Check, ImagePlus, X } from "lucide-react-native";
import { useT, type MessageKey } from "../i18n";
import { ApiError } from "../lib/api";
import {
  addPhotos,
  checkDraft,
  EXPENSE_KINDS,
  EXPENSE_SOURCES,
  MAX_PHOTOS,
  sourceFor,
  type ExpenseDraft,
  type ExpenseKind,
  type ExpenseSource,
} from "../lib/expense-core";
import { enqueue, flush, isNetworkError } from "../lib/queue";
import { SessionGoneError } from "../lib/owned-list";
import { cashDigits, digitsToTiyin, groupDigits, tiyinToApi } from "../lib/stop-view";
import { myTrip } from "../lib/trips";
import { useAsync } from "../lib/use-async";
import { useTheme } from "./theme-context";
import { Alert, Field, Pill, st as xs, TextField, useBottomPad, where } from "./expenses-v2";
import { Btn, Card, Header, v2text } from "./v2";

// HV-7 (2-qism): «Yangi xarajat» v2. Mantiq eski NewExpense (T8-1) bilan AYNAN bir xil — reys ixtiyoriy (reyssiz — oʻz pulidan),
// bir nechta rasm (kamera/galereya), oflayn navbat; faqat koʻrinish v2 (ranglar useTheme().p dan).

export function NewExpenseV2() {
  const { t } = useT();
  const { p } = useTheme();
  const bottom = useBottomPad();
  const active = useAsync(myTrip);
  const trip = active.data ?? null;
  const [tripId, setTripId] = useState<number | null | undefined>(undefined); // undefined — hali tanlanmagan (faol reys boʻlsa, oʻsha)
  const [kind, setKind] = useState<ExpenseKind>("REPAIR");
  const [source, setSource] = useState<ExpenseSource>("OWN");
  const [amount, setAmount] = useState("");
  const [price, setPrice] = useState("");
  const [liters, setLiters] = useState("");
  const [odometer, setOdometer] = useState("");
  const [note, setNote] = useState("");
  const [photos, setPhotos] = useState<string[]>([]);
  const [tried, setTried] = useState(false);
  // Forma davomida bitta kalit: qayta bosishda server oʻsha xarajatni qaytaradi (ikkinchisi yozilmaydi)
  const [clientUuid] = useState(() => Crypto.randomUUID());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const chosenTrip = tripId === undefined ? (trip?.id ?? null) : tripId;
  const effectiveSource = sourceFor(chosenTrip, source);
  const draft: ExpenseDraft = {
    kind,
    amount: digitsToTiyin(amount),
    source: effectiveSource,
    note,
    photo: photos[0] ?? null,
    liters,
    price: digitsToTiyin(price),
    odometer,
  };
  const problem = checkDraft(draft);

  async function fromCamera() {
    const perm = await ImagePicker.requestCameraPermissionsAsync();
    if (!perm.granted) return setError(t("stop.cameraDenied"));
    const shot = await ImagePicker.launchCameraAsync({ mediaTypes: ["images"], quality: 0.6, exif: false });
    if (!shot.canceled) setPhotos((ps) => addPhotos(ps, shot.assets.map((a) => a.uri)));
  }

  async function fromGallery() {
    const perm = await ImagePicker.requestMediaLibraryPermissionsAsync();
    if (!perm.granted) return setError(t("myexp.galleryDenied"));
    const res = await ImagePicker.launchImageLibraryAsync({
      mediaTypes: ["images"],
      quality: 0.6,
      exif: false,
      allowsMultipleSelection: true,
      selectionLimit: Math.max(1, MAX_PHOTOS - photos.length),
    });
    if (!res.canceled) setPhotos((ps) => addPhotos(ps, res.assets.map((a) => a.uri)));
  }

  async function save() {
    setTried(true);
    if (problem) return;
    setBusy(true);
    setError(null);
    const at = await where();
    const body = {
      kind,
      amount: tiyinToApi(draft.amount) ?? "0",
      source: effectiveSource,
      note: note.trim() || null,
      liters: kind === "FUEL" && liters.trim() ? liters.trim().replace(",", ".") : null,
      price: kind === "FUEL" ? tiyinToApi(draft.price) : null,
      odometer: odometer.trim() ? Number(odometer.trim()) : null,
      lat: at?.lat ?? null,
      lng: at?.lng ?? null,
      spentAt: new Date().toISOString(),
      clientUuid,
    };
    try {
      await enqueue({ kind: "driverExpense", tripId: chosenTrip, stopId: null, expense: body, uris: photos });
      await flush();
      router.back();
    } catch (e) {
      if (isNetworkError(e)) router.back();
      else setError(e instanceof SessionGoneError ? t("common.sessionGone") : e instanceof ApiError ? (e.problem.detail ?? t("common.loadError")) : t("common.loadError"));
    } finally {
      setBusy(false);
    }
  }

  const full = photos.length >= MAX_PHOTOS;
  return (
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: p.bg }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <Header title={t("exp.new")} back />
      <ScrollView contentContainerStyle={xs.body} keyboardShouldPersistTaps="handled">
        <Card style={xs.form}>
          <Text style={[v2text.lab, { color: p.text2 }]}>{t("myexp.trip")}</Text>
          <View style={xs.pills}>
            <Pill label={t("myexp.tripNone")} on={chosenTrip === null} onPress={() => setTripId(null)} />
            {trip ? <Pill label={trip.number} on={chosenTrip === trip.id} onPress={() => setTripId(trip.id)} /> : null}
          </View>
          {chosenTrip === null ? <Text style={[v2text.lab, { color: p.text2, lineHeight: 18 }]}>{t("myexp.tripHint")}</Text> : null}

          <Text style={[v2text.lab, { color: p.text2 }]}>{t("myexp.kindLabel")}</Text>
          <View style={xs.pills}>
            {EXPENSE_KINDS.map((k) => (
              <Pill key={k} label={t(`exp.kind.${k}` as MessageKey)} on={kind === k} onPress={() => setKind(k)} />
            ))}
          </View>

          <Field id="nexp-amount" label={t("exp.amount")} big error={tried && problem === "amount"}>
            <TextInput
              accessibilityLabelledBy="nexp-amount"
              accessibilityLabel={t("exp.amount")}
              value={groupDigits(amount)}
              onChangeText={(v) => setAmount(cashDigits(v))}
              keyboardType="number-pad"
              style={[xs.amount, { color: p.text }]}
            />
          </Field>

          {chosenTrip !== null ? (
            <>
              <Text style={[v2text.lab, { color: p.text2 }]}>{t("exp.source")}</Text>
              <View style={xs.pills}>
                {EXPENSE_SOURCES.map((s) => (
                  <Pill key={s} label={t(`exp.src.${s}` as MessageKey)} on={source === s} onPress={() => setSource(s)} />
                ))}
              </View>
            </>
          ) : null}
        </Card>

        <Card style={[xs.form, tried && problem === "photo" ? { borderColor: p.danger } : null]}>
          <Text style={[v2text.lab, { color: p.text2 }]}>{t("myexp.receipts")}</Text>
          {photos.length > 0 ? (
            <View style={st.photos}>
              {photos.map((uri) => (
                <View key={uri} style={st.thumbWrap}>
                  <Image source={{ uri }} style={[st.thumb, { backgroundColor: p.line }]} />
                  <Pressable
                    accessibilityRole="button"
                    accessibilityLabel={t("myexp.removePhoto")}
                    onPress={() => setPhotos((ps) => ps.filter((x) => x !== uri))}
                    hitSlop={8}
                    style={[st.remove, { backgroundColor: p.text }]}
                  >
                    <X size={16} strokeWidth={1.5} color={p.card} />
                  </Pressable>
                </View>
              ))}
            </View>
          ) : null}
          <View style={xs.pair}>
            <Btn label={t("myexp.camera")} icon={Camera} variant="secondary" disabled={full} onPress={() => void fromCamera()} style={{ flex: 1 }} />
            <Btn label={t("myexp.gallery")} icon={ImagePlus} variant="secondary" disabled={full} onPress={() => void fromGallery()} style={{ flex: 1 }} />
          </View>
          {full ? <Text style={[v2text.lab, { color: p.text2 }]}>{t("myexp.photosMax")}</Text> : null}
          {tried && problem === "photo" ? <Alert>{t("exp.err.photo")}</Alert> : null}
        </Card>

        <Card style={xs.form}>
          {kind === "FUEL" ? (
            <View style={xs.pair}>
              <View style={{ flex: 1 }}>
                <TextField id="nexp-liters" label={t("exp.liters")} value={liters} onChange={setLiters} keyboardType="decimal-pad" />
              </View>
              <View style={{ flex: 1 }}>
                <TextField id="nexp-price" label={t("exp.price")} value={groupDigits(price)} onChange={(v) => setPrice(cashDigits(v))} keyboardType="number-pad" />
              </View>
            </View>
          ) : null}
          <TextField id="nexp-odometer" label={t("exp.odometer")} value={odometer} onChange={(v) => setOdometer(v.replace(/\D/g, ""))} keyboardType="number-pad" />
          <TextField id="nexp-note" label={kind === "OTHER" ? t("exp.noteRequired") : t("exp.note")} value={note} onChange={setNote} maxLength={300} />
        </Card>
        {tried && problem && problem !== "photo" ? <Alert>{t(`exp.err.${problem}` as MessageKey)}</Alert> : null}
        {error ? <Alert>{error}</Alert> : null}
      </ScrollView>
      <View style={[xs.footer, { backgroundColor: p.card, borderTopColor: p.line, paddingBottom: bottom }]}>
        <Btn label={t("exp.save")} icon={Check} loading={busy} onPress={() => void save()} />
      </View>
    </KeyboardAvoidingView>
  );
}

const st = StyleSheet.create({
  photos: { flexDirection: "row", flexWrap: "wrap", gap: 8 },
  thumbWrap: { width: 76, height: 76 },
  thumb: { width: 76, height: 76, borderRadius: 12 },
  remove: { position: "absolute", top: 4, right: 4, width: 28, height: 28, borderRadius: 14, alignItems: "center", justifyContent: "center" },
});
