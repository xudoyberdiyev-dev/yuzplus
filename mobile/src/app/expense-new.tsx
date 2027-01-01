import { useState } from "react";
import { Image, KeyboardAvoidingView, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
import { router } from "expo-router";
import * as Crypto from "expo-crypto";
import * as ImagePicker from "expo-image-picker";
import * as Location from "expo-location";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Camera, Check, ChevronLeft, ImagePlus, X } from "lucide-react-native";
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
import { Card, Chip, Notice } from "../ui/blocks";
import { Button } from "../ui/parts";
import { color, font, radius, space, text } from "../ui/theme";
import { useTheme } from "../ui/theme-context";
import { NewExpenseV2 } from "../ui/expense-new-v2";

async function where(): Promise<{ lat: number; lng: number } | null> {
  try {
    const perm = await Location.getForegroundPermissionsAsync();
    if (!perm.granted) return null;
    const p = await Location.getLastKnownPositionAsync();
    return p ? { lat: Math.round(p.coords.latitude * 1e6) / 1e6, lng: Math.round(p.coords.longitude * 1e6) / 1e6 } : null;
  } catch {
    return null;
  }
}

/**
 * T8-1: «Yangi xarajat» — reys ixtiyoriy (reyssiz — oʻz pulidan), bir nechta rasm kameradan yoki galereyadan,
 * oflayn navbat (internet yoʻq boʻlsa ham yoʻqolmaydi).
 */
/** HV-7: «Yangi imkoniyatlar» yoqilgan boʻlsa — v2 koʻrinish, aks holda eski ekran oʻzgarishsiz. */
export default function NewExpense() {
  const { newUi } = useTheme();
  return newUi ? <NewExpenseV2 /> : <NewExpenseV1 />;
}

function NewExpenseV1() {
  const { t } = useT();
  const insets = useSafeAreaInsets();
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
    if (!shot.canceled) setPhotos((p) => addPhotos(p, shot.assets.map((a) => a.uri)));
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
    if (!res.canceled) setPhotos((p) => addPhotos(p, res.assets.map((a) => a.uri)));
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

  return (
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: color.background }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <View style={[styles.header, { paddingTop: insets.top + 12 }]}>
        <Pressable accessibilityRole="button" accessibilityLabel={t("stop.back")} onPress={() => router.back()} hitSlop={12} style={styles.back}>
          <ChevronLeft size={24} strokeWidth={1.5} color={color.textPrimary} />
        </Pressable>
        <Text style={text.title}>{t("exp.new")}</Text>
      </View>
      <ScrollView contentContainerStyle={styles.body} keyboardShouldPersistTaps="handled">
        <Card>
          <Text style={text.label}>{t("myexp.trip")}</Text>
          <View style={styles.chips}>
            <Pressable accessibilityRole="button" onPress={() => setTripId(null)}>
              <Chip label={t("myexp.tripNone")} tone={chosenTrip === null ? "info" : "neutral"} icon={chosenTrip === null ? Check : undefined} />
            </Pressable>
            {trip ? (
              <Pressable accessibilityRole="button" onPress={() => setTripId(trip.id)}>
                <Chip label={trip.number} tone={chosenTrip === trip.id ? "info" : "neutral"} icon={chosenTrip === trip.id ? Check : undefined} />
              </Pressable>
            ) : null}
          </View>
          {chosenTrip === null ? <Text style={[text.caption, { fontSize: 13 }]}>{t("myexp.tripHint")}</Text> : null}

          <Text style={text.label}>{t("myexp.kindLabel")}</Text>
          <View style={styles.chips}>
            {EXPENSE_KINDS.map((k) => (
              <Pressable key={k} accessibilityRole="button" onPress={() => setKind(k)}>
                <Chip label={t(`exp.kind.${k}` as MessageKey)} tone={kind === k ? "info" : "neutral"} icon={kind === k ? Check : undefined} />
              </Pressable>
            ))}
          </View>

          <Text style={text.label}>{t("exp.amount")}</Text>
          <TextInput
            value={groupDigits(amount)}
            onChangeText={(v) => setAmount(cashDigits(v))}
            keyboardType="number-pad"
            style={[styles.amount, tried && problem === "amount" && { borderColor: color.danger }]}
          />

          {chosenTrip !== null ? (
            <>
              <Text style={text.label}>{t("exp.source")}</Text>
              <View style={styles.chips}>
                {EXPENSE_SOURCES.map((s) => (
                  <Pressable key={s} accessibilityRole="button" onPress={() => setSource(s)}>
                    <Chip label={t(`exp.src.${s}` as MessageKey)} tone={source === s ? "info" : "neutral"} icon={source === s ? Check : undefined} />
                  </Pressable>
                ))}
              </View>
            </>
          ) : null}

          <Text style={text.label}>{t("myexp.receipts")}</Text>
          <View style={styles.photos}>
            {photos.map((uri) => (
              <View key={uri} style={styles.thumbWrap}>
                <Image source={{ uri }} style={styles.thumb} />
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={t("myexp.removePhoto")}
                  onPress={() => setPhotos((p) => p.filter((x) => x !== uri))}
                  hitSlop={8}
                  style={styles.remove}
                >
                  <X size={14} strokeWidth={2} color={color.surface} />
                </Pressable>
              </View>
            ))}
          </View>
          <View style={{ flexDirection: "row", gap: space.sm }}>
            <Pressable accessibilityRole="button" onPress={() => void fromCamera()} disabled={photos.length >= MAX_PHOTOS} style={styles.pick}>
              <Camera size={18} strokeWidth={1.5} color={color.textPrimary} />
              <Text style={styles.pickText}>{t("myexp.camera")}</Text>
            </Pressable>
            <Pressable accessibilityRole="button" onPress={() => void fromGallery()} disabled={photos.length >= MAX_PHOTOS} style={styles.pick}>
              <ImagePlus size={18} strokeWidth={1.5} color={color.textPrimary} />
              <Text style={styles.pickText}>{t("myexp.gallery")}</Text>
            </Pressable>
          </View>
          {photos.length >= MAX_PHOTOS ? <Text style={[text.caption, { fontSize: 13 }]}>{t("myexp.photosMax")}</Text> : null}
          {tried && problem === "photo" ? <Notice>{t("exp.err.photo")}</Notice> : null}

          {kind === "FUEL" ? (
            <View style={{ flexDirection: "row", gap: space.sm }}>
              <View style={{ flex: 1, gap: 4 }}>
                <Text style={text.label}>{t("exp.liters")}</Text>
                <TextInput value={liters} onChangeText={setLiters} keyboardType="decimal-pad" style={styles.input} />
              </View>
              <View style={{ flex: 1, gap: 4 }}>
                <Text style={text.label}>{t("exp.price")}</Text>
                <TextInput value={groupDigits(price)} onChangeText={(v) => setPrice(cashDigits(v))} keyboardType="number-pad" style={styles.input} />
              </View>
            </View>
          ) : null}
          <Text style={text.label}>{t("exp.odometer")}</Text>
          <TextInput value={odometer} onChangeText={(v) => setOdometer(v.replace(/\D/g, ""))} keyboardType="number-pad" style={styles.input} />
          <Text style={text.label}>{kind === "OTHER" ? t("exp.noteRequired") : t("exp.note")}</Text>
          <TextInput value={note} onChangeText={setNote} maxLength={300} style={styles.input} />
          {tried && problem && problem !== "photo" ? <Notice>{t(`exp.err.${problem}` as MessageKey)}</Notice> : null}
          {error ? <Notice>{error}</Notice> : null}
          <Button label={t("exp.save")} icon={Check} loading={busy} onPress={() => void save()} />
        </Card>
      </ScrollView>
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
  body: { padding: space.lg, gap: space.md, paddingBottom: 32 },
  chips: { flexDirection: "row", flexWrap: "wrap", gap: space.sm },
  photos: { flexDirection: "row", flexWrap: "wrap", gap: space.sm },
  thumbWrap: { width: 76, height: 76 },
  thumb: { width: 76, height: 76, borderRadius: radius.control, backgroundColor: color.border },
  remove: {
    position: "absolute",
    top: 4,
    right: 4,
    width: 22,
    height: 22,
    borderRadius: 11,
    backgroundColor: color.textPrimary,
    alignItems: "center",
    justifyContent: "center",
  },
  pick: {
    flex: 1,
    minHeight: 44,
    flexDirection: "row",
    alignItems: "center",
    justifyContent: "center",
    gap: 8,
    borderWidth: 1,
    borderColor: color.border,
    borderRadius: radius.control,
    backgroundColor: color.surface,
  },
  pickText: { fontFamily: font.semibold, fontSize: 15, color: color.textPrimary },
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
  input: {
    height: 44,
    borderWidth: 1,
    borderColor: color.border,
    borderRadius: radius.control,
    paddingHorizontal: 12,
    fontFamily: font.regular,
    fontSize: 15,
    color: color.textPrimary,
    backgroundColor: color.surface,
  },
});
