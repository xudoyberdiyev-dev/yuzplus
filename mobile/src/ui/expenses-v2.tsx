import { useCallback, useRef, useState, type ReactNode } from "react";
import {
  KeyboardAvoidingView,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  View,
  type KeyboardTypeOptions,
} from "react-native";
import { useFocusEffect, useLocalSearchParams } from "expo-router";
import * as Crypto from "expo-crypto";
import * as ImagePicker from "expo-image-picker";
import * as Location from "expo-location";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import {
  Camera,
  Check,
  CircleCheck,
  CircleEllipsis,
  CircleX,
  Clock,
  Fuel,
  Plus,
  Receipt,
  Utensils,
  Wrench,
  type LucideIcon,
} from "lucide-react-native";
import { useT, type MessageKey } from "../i18n";
import { ApiError } from "../lib/api";
import { formatDayMonth, formatTiyinAuto, toTiyin } from "../lib/format";
import {
  advanceLeft,
  advancePercent,
  checkDraft,
  defaultSource,
  EXPENSE_KINDS,
  EXPENSE_SOURCES,
  litersText,
  type ExpenseDraft,
  type ExpenseKind,
} from "../lib/expense-core";
import { enqueue, flush, isNetworkError } from "../lib/queue";
import { SessionGoneError } from "../lib/owned-list";
import { cashDigits, digitsToTiyin, groupDigits, tiyinToApi } from "../lib/stop-view";
import { tripMoney, type TripExpense, type TripMoney } from "../lib/trips";
import { useAsync } from "../lib/use-async";
import { useQueueInfo } from "../lib/use-queue";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { StateError, StateLoading, StateScreen } from "./states-v2";
import { Btn, Card, Chip, Header, v2text } from "./v2";

// HV-7 (2-qism): «Yoʻl xarajatlari» v2 (dizayn: 11 Xarajat). Mantiq eski ExpensesScreen (HD2) bilan AYNAN bir xil —
// avans qoldigʻi, xarajat turi/manbasi, yoqilgʻida chek rasmi majburiy, oflayn navbat; faqat koʻrinish v2 (ranglar useTheme().p dan).

const EMPTY: ExpenseDraft = { kind: "FUEL", amount: 0n, source: "ADVANCE", note: "", photo: null, liters: "", price: 0n, odometer: "" };

/** Joylashuv ixtiyoriy: ruxsat boʻlsa — tezda oxirgi maʼlum nuqta. */
export async function where(): Promise<{ lat: number; lng: number } | null> {
  try {
    const perm = await Location.getForegroundPermissionsAsync();
    if (!perm.granted) return null;
    const p = await Location.getLastKnownPositionAsync();
    return p ? { lat: Math.round(p.coords.latitude * 1e6) / 1e6, lng: Math.round(p.coords.longitude * 1e6) / 1e6 } : null;
  } catch {
    return null;
  }
}

export const KIND_ICON: Record<ExpenseKind, LucideIcon> = {
  FUEL: Fuel,
  MEAL: Utensils,
  TOLL: Receipt,
  REPAIR: Wrench,
  OTHER: CircleEllipsis,
};

/**
 * `tripId` berilmasa — URL parametri (`/expenses?trip=…`). `asTab` — pastki menyudagi «Xarajat» ichida (HV-7 3-qism):
 * orqaga tugmasi yoʻq, ekranga qaytilganda roʻyxat yangilanadi. `top` — roʻyxat tepasidagi qoʻshimcha blok (koʻrinish tanlovi).
 */
export function ExpensesV2({ tripId: tripIdProp, asTab = false, top }: { tripId?: number; asTab?: boolean; top?: ReactNode } = {}) {
  const { t } = useT();
  const { p } = useTheme();
  const { trip } = useLocalSearchParams<{ trip: string }>();
  const tripId = tripIdProp ?? Number(trip);
  const money = useAsync(() => tripMoney(tripId));
  const reload = money.reload;
  // Tab ichida: boshqa ekranda (masalan, «Yangi xarajat») qoʻshilgani qaytganda koʻrinsin; birinchi fokusda — useAsync oʻzi yuklaydi
  const firstFocus = useRef(true);
  useFocusEffect(
    useCallback(() => {
      if (firstFocus.current) {
        firstFocus.current = false;
        return;
      }
      if (asTab) void reload();
    }, [asTab, reload]),
  );
  const queue = useQueueInfo();
  const [form, setForm] = useState<ExpenseDraft | null>(null);
  const [amount, setAmount] = useState("");
  const [price, setPrice] = useState("");
  const [tried, setTried] = useState(false);
  // Ochilgan forma davomida bitta kalit: qayta bosishda server oʻsha xarajatni qaytaradi (ikkinchisi yozilmaydi)
  const [clientUuid, setClientUuid] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  if (money.loading && money.data === undefined)
    return (
      <StateScreen>
        <StateLoading label={t("hv.exp.loading")} />
      </StateScreen>
    );
  const data: TripMoney | undefined = money.data;
  const queued = queue.items.filter((q) => q.kind === "expense" && q.tripId === tripId);
  const advance = data ? toTiyin(data.advanceOpen) : 0n;
  const left = advanceLeft(
    advance,
    (data?.expenses ?? [])
      .filter((x) => !x.settled)
      .map((x) => ({ amount: toTiyin(x.amount), source: x.source, rejected: x.status === "REJECTED" })),
  );
  const pct = advancePercent(left, advance);

  function open() {
    setForm({ ...EMPTY, source: defaultSource(left, 0n) });
    setClientUuid(Crypto.randomUUID());
    setAmount("");
    setPrice("");
    setTried(false);
    setError(null);
  }

  async function takeReceipt() {
    const perm = await ImagePicker.requestCameraPermissionsAsync();
    if (!perm.granted) return setError(t("stop.cameraDenied"));
    const shot = await ImagePicker.launchCameraAsync({ mediaTypes: ["images"], quality: 0.6, exif: false });
    const asset = shot.canceled ? null : shot.assets[0];
    if (asset && form) setForm({ ...form, photo: asset.uri });
  }

  const draft: ExpenseDraft | null = form ? { ...form, amount: digitsToTiyin(amount), price: digitsToTiyin(price) } : null;
  const problem = draft ? checkDraft(draft) : null;

  async function save() {
    setTried(true);
    if (!draft || problem) return;
    setBusy(true);
    setError(null);
    const at = await where();
    const body = {
      kind: draft.kind,
      amount: tiyinToApi(draft.amount) ?? "0",
      source: draft.source,
      note: draft.note.trim() || null,
      liters: draft.kind === "FUEL" && draft.liters.trim() ? draft.liters.trim().replace(",", ".") : null,
      price: draft.kind === "FUEL" ? tiyinToApi(draft.price) : null,
      odometer: draft.odometer.trim() ? Number(draft.odometer.trim()) : null,
      lat: at?.lat ?? null,
      lng: at?.lng ?? null,
      spentAt: new Date().toISOString(),
      clientUuid,
    };
    try {
      // Navbat orqali: internet yoʻq boʻlsa ham yoʻqolmaydi; bor boʻlsa darhol yuboriladi
      await enqueue({ kind: "expense", tripId, stopId: null, expense: body, uri: draft.photo });
      await flush();
      setForm(null);
      await money.reload();
    } catch (e) {
      if (!isNetworkError(e)) setError(e instanceof SessionGoneError ? t("common.sessionGone") : e instanceof ApiError ? (e.problem.detail ?? t("common.loadError")) : t("common.loadError"));
    } finally {
      setBusy(false);
    }
  }

  return (
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: p.bg }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <Header title={t("exp.title")} sub={data?.tripNumber} back={!asTab} />
      <ScrollView contentContainerStyle={st.body} keyboardShouldPersistTaps="handled">
        {top}
        {money.error && !data ? (
          <StateError retry={() => void money.reload()} />
        ) : null}
        {data ? (
          <Card style={st.advance}>
            <View style={st.between}>
              <Text style={[v2text.lab, { color: p.text2 }]}>{t("exp.advanceLeft")}</Text>
              <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.exp.given", { amount: formatTiyinAuto(advance) })}</Text>
            </View>
            <Text style={[st.balance, { color: left < 0n ? p.danger : p.text }]}>{formatTiyinAuto(left)}</Text>
            <View
              accessible
              accessibilityRole="progressbar"
              accessibilityLabel={t("exp.advanceLeft")}
              accessibilityValue={{ min: 0, max: 100, now: pct }}
              style={[st.bar, { backgroundColor: p.line }]}
            >
              <View style={[st.barFill, { width: `${pct}%`, backgroundColor: p.accent }]} />
            </View>
          </Card>
        ) : null}

        {form ? (
          <Card highlight style={st.form}>
            <Text accessibilityRole="header" style={[v2text.strong, { color: p.text }]}>
              {t("exp.new")}
            </Text>
            <View style={st.pills} accessibilityRole="radiogroup">
              {EXPENSE_KINDS.map((k) => (
                <Pill key={k} label={t(`exp.kind.${k}` as MessageKey)} on={form.kind === k} onPress={() => setForm({ ...form, kind: k as ExpenseKind })} />
              ))}
            </View>
            <Field id="exp-amount" label={t("exp.amount")} big error={tried && problem === "amount"}>
              <TextInput
                accessibilityLabelledBy="exp-amount"
                accessibilityLabel={t("exp.amount")}
                value={groupDigits(amount)}
                onChangeText={(v) => {
                  const d = cashDigits(v);
                  setAmount(d);
                  if (form.source !== "OWN") setForm({ ...form, source: defaultSource(left, digitsToTiyin(d)) });
                }}
                keyboardType="number-pad"
                style={[st.amount, { color: p.text }]}
              />
            </Field>
            <Text style={[v2text.lab, { color: p.text2 }]}>{t("exp.source")}</Text>
            <View style={st.pills} accessibilityRole="radiogroup">
              {EXPENSE_SOURCES.map((s) => (
                <Pill key={s} label={t(`exp.src.${s}` as MessageKey)} on={form.source === s} onPress={() => setForm({ ...form, source: s })} />
              ))}
            </View>
            {form.kind === "FUEL" ? (
              <>
                <Pressable
                  accessibilityRole="button"
                  onPress={() => void takeReceipt()}
                  style={(s) => [
                    st.receipt,
                    { borderColor: tried && problem === "photo" ? p.danger : form.photo ? p.ok : p.line, backgroundColor: form.photo ? p.okBg : p.card },
                    s.pressed && { opacity: 0.7 },
                  ]}
                >
                  {form.photo ? <CircleCheck size={20} strokeWidth={1.5} color={p.ok} /> : <Camera size={20} strokeWidth={1.5} color={p.softText} />}
                  <Text style={[v2text.body, { color: form.photo ? p.ok : p.text, flex: 1 }]}>{form.photo ? t("exp.receiptDone") : t("exp.receipt")}</Text>
                </Pressable>
                <View style={st.pair}>
                  <View style={{ flex: 1 }}>
                    <TextField id="exp-liters" label={t("exp.liters")} value={form.liters} onChange={(v) => setForm({ ...form, liters: v })} keyboardType="decimal-pad" />
                  </View>
                  <View style={{ flex: 1 }}>
                    <TextField id="exp-price" label={t("exp.price")} value={groupDigits(price)} onChange={(v) => setPrice(cashDigits(v))} keyboardType="number-pad" />
                  </View>
                </View>
              </>
            ) : null}
            <TextField
              id="exp-odometer"
              label={t("exp.odometer")}
              value={form.odometer}
              onChange={(v) => setForm({ ...form, odometer: v.replace(/\D/g, "") })}
              keyboardType="number-pad"
            />
            <TextField
              id="exp-note"
              label={form.kind === "OTHER" ? t("exp.noteRequired") : t("exp.note")}
              value={form.note}
              onChange={(v) => setForm({ ...form, note: v })}
              maxLength={300}
            />
            {tried && problem ? <Alert>{t(`exp.err.${problem}` as MessageKey)}</Alert> : null}
            {error ? <Alert>{error}</Alert> : null}
            <Btn label={t("exp.save")} icon={Check} loading={busy} onPress={() => void save()} />
            <Btn label={t("exp.cancel")} variant="ghost" onPress={() => setForm(null)} />
          </Card>
        ) : (
          <Btn label={t("exp.add")} icon={Plus} onPress={open} />
        )}
        {data ? <Text style={[v2text.lab, { color: p.text2, lineHeight: 18 }]}>{t("exp.hint")}</Text> : null}

        {queued.length > 0 ? <Info>{t("exp.queued", { count: queued.length })}</Info> : null}
        {data && data.expenses.length === 0 && queued.length === 0 ? <Text style={[v2text.body, { color: p.text2, fontSize: 14 }]}>{t("exp.empty")}</Text> : null}
        {data?.expenses.map((x) => (
          <ExpenseRow key={x.id} x={x} />
        ))}
      </ScrollView>
    </KeyboardAvoidingView>
  );
}

/** Xarajat qatori (dizayn: ikonka · turi / manba · summa va holat). `withTrip` — oy roʻyxatida: sana va reys raqami (yoki «reyssiz»). */
export function ExpenseRow({ x, withTrip = false }: { x: TripExpense; withTrip?: boolean }) {
  const { t } = useT();
  const { p } = useTheme();
  const Icon = KIND_ICON[x.kind];
  const noReceipt = x.kind === "FUEL" && x.photos === 0;
  const title = `${t(`exp.kind.${x.kind}` as MessageKey)}${x.kind === "FUEL" && x.liters ? ` · ${t("hv.exp.liters", { liters: litersText(x.liters) })}` : ""}`;
  const parts = withTrip ? [formatDayMonth(x.spentAt), x.tripNumber ?? t("myexp.noTrip")] : [];
  parts.push(t(`exp.src.${x.source}` as MessageKey));
  if (x.note) parts.push(x.note);
  if (x.kind === "FUEL") parts.push(noReceipt ? t("exp.noReceipt") : t("hv.exp.receiptOk"));
  // Eski ekrandagi kabi — har xarajatda rasm soni (yoqilgʻida chek yoʻq boʻlsa, yuqoridagi «chek yoʻq» yetarli)
  if (!noReceipt) parts.push(t("myexp.photos", { count: x.photos }));
  return (
    <Card style={st.rowCard}>
      <View style={st.row}>
        <View style={[st.kindIcon, { backgroundColor: p.soft }]}>
          <Icon size={20} strokeWidth={1.5} color={p.softText} />
        </View>
        <View style={{ flex: 1, minWidth: 0 }}>
          <Text style={[st.rowTitle, { color: p.text }]} numberOfLines={2}>
            {title}
          </Text>
          <Text style={[v2text.lab, { color: noReceipt ? p.danger : p.text2 }]}>{parts.join(" · ")}</Text>
        </View>
        <View style={st.rowRight}>
          <Text style={[v2text.strong, { color: p.text }]}>{formatTiyinAuto(toTiyin(x.amount))}</Text>
          {x.status === "APPROVED" ? (
            <Chip tone="ok" icon={CircleCheck} label={t("exp.st.APPROVED")} />
          ) : x.status === "REJECTED" ? (
            <Chip tone="danger" icon={CircleX} label={t("exp.st.REJECTED")} />
          ) : (
            <Chip tone="warn" icon={Clock} label={t("exp.st.PENDING")} />
          )}
        </View>
      </View>
      {x.rejectReason ? <Text style={[v2text.lab, { color: p.danger, marginTop: 6 }]}>{x.rejectReason}</Text> : null}
    </Card>
  );
}

/** Tanlov tugmasi (tur, manba, reys): tanlangani — urgʻu foni va ✓. */
export function Pill({ label, on, onPress }: { label: string; on: boolean; onPress: () => void }) {
  const { p } = useTheme();
  return (
    <Pressable
      accessibilityRole="radio"
      accessibilityState={{ checked: on }}
      onPress={onPress}
      style={(s) => [st.pill, { backgroundColor: on ? p.soft : p.card, borderColor: on ? p.accent : p.line }, s.pressed && { opacity: 0.7 }]}
    >
      {on ? <Check size={16} strokeWidth={1.5} color={p.softText} /> : null}
      <Text style={[st.pillText, { color: on ? p.softText : p.text }]}>{label}</Text>
    </Pressable>
  );
}

/** Yorliq + ramka (summa maydoni — katta). */
export function Field({ id, label, big, error, children }: { id: string; label: string; big?: boolean; error?: boolean; children: ReactNode }) {
  const { p } = useTheme();
  return (
    <View style={{ gap: 4 }}>
      <Text nativeID={id} style={[v2text.lab, { color: p.text2 }]}>
        {label}
      </Text>
      <View style={[big ? st.bigField : st.field, { borderColor: error ? p.danger : big ? p.accent : p.line, backgroundColor: p.card }]}>{children}</View>
    </View>
  );
}

export function TextField({
  id,
  label,
  value,
  onChange,
  keyboardType,
  maxLength,
}: {
  id: string;
  label: string;
  value: string;
  onChange: (v: string) => void;
  keyboardType?: KeyboardTypeOptions;
  maxLength?: number;
}) {
  const { p } = useTheme();
  return (
    <Field id={id} label={label}>
      <TextInput
        accessibilityLabelledBy={id}
        accessibilityLabel={label}
        value={value}
        onChangeText={onChange}
        keyboardType={keyboardType}
        maxLength={maxLength}
        style={[st.input, { color: p.text }]}
      />
    </Field>
  );
}

/** Xato: nima boʻldi + nima qilish kerak (matn kalitdan). */
export function Alert({ children }: { children: string }) {
  const { p } = useTheme();
  return (
    <Card style={{ backgroundColor: p.dangerBg, borderColor: p.dangerBg }}>
      <Text accessibilityRole="alert" style={[v2text.body, { color: p.danger, fontSize: 14 }]}>
        {children}
      </Text>
    </Card>
  );
}

export function Info({ children }: { children: string }) {
  const { p } = useTheme();
  return (
    <Card style={{ backgroundColor: p.infoBg, borderColor: p.infoBg }}>
      <Text style={[v2text.body, { color: p.info, fontSize: 14 }]}>{children}</Text>
    </Card>
  );
}

/** Pastki boʻsh joy (tizim paneli ustida). */
export function useBottomPad(): number {
  return useSafeAreaInsets().bottom + 16;
}

export const st = StyleSheet.create({
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  between: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 8 },
  advance: { padding: 14 },
  balance: { fontFamily: font.bold, fontSize: 26, lineHeight: 32, marginTop: 2 },
  bar: { height: 8, borderRadius: 4, overflow: "hidden", marginTop: 8 },
  barFill: { height: "100%", borderRadius: 4 },
  form: { gap: 10 },
  pills: { flexDirection: "row", flexWrap: "wrap", gap: 8 },
  pill: { flexDirection: "row", alignItems: "center", gap: 6, minHeight: 44, paddingHorizontal: 14, borderRadius: 12, borderWidth: 1 },
  pillText: { fontFamily: font.medium, fontSize: 14 },
  bigField: { height: 56, borderWidth: 1.5, borderRadius: 12, paddingHorizontal: 14, justifyContent: "center" },
  field: { height: 48, borderWidth: 1, borderRadius: 12, paddingHorizontal: 12, justifyContent: "center" },
  amount: { fontFamily: font.bold, fontSize: 22, textAlign: "right" },
  input: { fontFamily: font.regular, fontSize: 15 },
  receipt: { flexDirection: "row", alignItems: "center", gap: 10, minHeight: 48, borderWidth: 1, borderRadius: 12, paddingHorizontal: 12 },
  pair: { flexDirection: "row", gap: 8 },
  rowCard: { paddingHorizontal: 12, paddingVertical: 10 },
  row: { flexDirection: "row", alignItems: "center", gap: 10 },
  kindIcon: { width: 40, height: 40, borderRadius: 10, alignItems: "center", justifyContent: "center" },
  rowTitle: { fontFamily: font.semibold, fontSize: 14, lineHeight: 19 },
  rowRight: { alignItems: "flex-end", gap: 4, maxWidth: "45%" },
  footer: { borderTopWidth: 1, paddingHorizontal: 16, paddingTop: 10, gap: 8 },
});
