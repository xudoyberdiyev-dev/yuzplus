import { useCallback, useEffect, useRef, useState } from "react";
import { Pressable, StyleSheet, Text, View } from "react-native";
import { router, useFocusEffect } from "expo-router";
import { setStatusBarStyle } from "expo-status-bar";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Delete, Fingerprint } from "lucide-react-native";
import { useT } from "../i18n";
import { isComplete, PIN_LENGTH, popDigit, pushDigit } from "../lib/pin";
import { logout } from "../lib/auth";
import { checkPin, hasPin, resetPinFailures, savePin } from "../lib/pin-store";
import { getMe } from "../lib/session";
import { authenticateBiometric, biometricAvailable } from "../lib/biometric";
import { canOfferBiometric } from "../lib/biometric-core";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { BrandLarge, Btn, v2text } from "./v2";
import { firstName } from "./trip-parts";

// HV-8 «PIN» v2 (dizayn: design/haydovchi-v2/gen.py → «# 02 PIN»). Mantiq eski ekranlar bilan AYNAN bir xil
// (src/app/pin.tsx, pin-set.tsx → …V1); faqat koʻrinish va barmoq izi tugmasi qoʻshilgan.

/** Holat paneli: fon ochiq boʻlsa — qora yozuv, tungi — oq; ekrandan chiqilganda eski (qora) holat. */
function useSchemeStatusBar() {
  const { scheme } = useTheme();
  useFocusEffect(
    useCallback(() => {
      setStatusBarStyle(scheme === "dark" ? "light" : "dark");
      return () => setStatusBarStyle("dark");
    }, [scheme]),
  );
}

function Dots({ count, label }: { count: number; label: string }) {
  const { p } = useTheme();
  return (
    <View accessible accessibilityLabel={label} style={s.dots}>
      {Array.from({ length: PIN_LENGTH }, (_, i) => (
        <View key={i} style={[s.dot, i < count ? { backgroundColor: p.accent, borderColor: p.accent } : { borderColor: p.line }]} />
      ))}
    </View>
  );
}

/** 3×4 tugmalar: chap pastda — barmoq izi (boʻlsa), oʻrtada 0, oʻngda oʻchirish. Tugmalar 64px. */
function KeypadV2({ onDigit, onDelete, onBiometric }: { onDigit: (d: string) => void; onDelete: () => void; onBiometric?: () => void }) {
  const { p } = useTheme();
  const { t } = useT();
  const keys = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "bio", "0", "del"];
  return (
    <View style={s.pad}>
      {keys.map((k) =>
        k === "bio" ? (
          onBiometric ? (
            <Pressable key={k} accessibilityRole="button" accessibilityLabel={t("hv.pin.biometric")} onPress={onBiometric} style={({ pressed }) => [s.key, pressed && { backgroundColor: p.soft }]}>
              <Fingerprint size={28} strokeWidth={1.5} color={p.softText} />
            </Pressable>
          ) : (
            <View key={k} style={s.key} />
          )
        ) : k === "del" ? (
          <Pressable key={k} accessibilityRole="button" accessibilityLabel={t("pin.delete")} onPress={onDelete} style={({ pressed }) => [s.key, pressed && { backgroundColor: p.line }]}>
            <Delete size={26} strokeWidth={1.5} color={p.text2} />
          </Pressable>
        ) : (
          <Pressable key={k} accessibilityRole="button" accessibilityLabel={k} onPress={() => onDigit(k)} style={({ pressed }) => [s.key, { backgroundColor: pressed ? p.line : p.card }]}>
            <Text style={[s.keyText, { color: p.text }]}>{k}</Text>
          </Pressable>
        ),
      )}
    </View>
  );
}

/** PIN bilan kirish (v2) + barmoq izi. */
export function PinEnterV2() {
  const { t } = useT();
  const { p } = useTheme();
  const insets = useSafeAreaInsets();
  const [pin, setPin] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [name, setName] = useState("");
  const [bio, setBio] = useState(false);
  const bioBusy = useRef(false);
  useSchemeStatusBar();

  useEffect(() => {
    let alive = true;
    void getMe().then((me) => alive && setName(firstName(me?.fullName)));
    // Barmoq izi: faqat PIN oʻrnatilgan va modul (yangi APK) + yozilgan barmoq izi boʻlsa; aks holda tugma yoʻq
    void Promise.all([hasPin(), biometricAvailable()])
      .then(([pinSet, available]) => alive && setBio(canOfferBiometric({ newUi: true, hasPin: pinSet, available })))
      .catch(() => undefined);
    return () => {
      alive = false;
    };
  }, []);

  function digit(d: string) {
    const next = pushDigit(pin, d);
    setPin(next);
    if (!isComplete(next)) return;
    void checkPin(next).then((r) => {
      setPin("");
      if (r.ok) return router.replace("/home");
      if (r.locked) {
        setError(t("pin.locked"));
        void logout().then(() => router.replace("/login"));
        return;
      }
      setError(t("pin.wrong", { left: r.left }));
    });
  }

  // Muvaffaqiyat — PIN toʻgʻri kiritilgandagi xuddi shu yoʻl (hisoblagich nolga, /home). PIN oʻrnini bosmaydi: bekor qilinsa/xato — PIN bilan davom.
  async function biometric() {
    if (bioBusy.current) return;
    bioBusy.current = true;
    try {
      // PIN bloklanib oʻchirilgan boʻlsa — barmoq izi ham ishlamaydi
      if (!(await hasPin())) return;
      const r = await authenticateBiometric({ prompt: t("hv.pin.biometricPrompt"), cancel: t("hv.pin.biometricCancel") });
      if (r === "ok") {
        // Tizim oynasi ochiq turganda PIN bloklanib chiqilgan boʻlishi mumkin — unda /home ga oʻtilmaydi
        if (!(await hasPin())) return;
        // Toʻgʻri PIN kabi: xato urinishlar hisoblagichi nolga tushadi (checkPin bilan bir xil), keyin oʻsha yoʻl
        await resetPinFailures();
        router.replace("/home");
        return;
      }
      if (r === "fail") setError(t("hv.pin.biometricFailed"));
    } finally {
      bioBusy.current = false;
    }
  }

  return (
    <View style={[s.root, { backgroundColor: p.bg, paddingTop: insets.top + 40, paddingBottom: insets.bottom + 24 }]}>
      <View style={s.head}>
        <BrandLarge size="md" />
        <Text accessibilityRole="header" style={[s.title, { color: p.text }]}>
          {t("pin.enter")}
        </Text>
        {name ? <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.pin.hello", { name })}</Text> : null}
        <View style={{ marginTop: 22, marginBottom: 6 }}>
          <Dots count={pin.length} label={t("pin.progress", { count: pin.length })} />
        </View>
        <Text accessibilityLiveRegion="polite" style={[v2text.lab, s.msg, { color: error ? p.danger : p.text2 }]}>
          {error ?? t("pin.limit")}
        </Text>
      </View>
      <View style={{ flex: 1 }} />
      <KeypadV2 onDigit={digit} onDelete={() => setPin(popDigit(pin))} onBiometric={bio ? () => void biometric() : undefined} />
      <Btn variant="ghost" label={t("pin.forgot")} onPress={() => void logout().then(() => router.replace("/login"))} style={{ marginTop: 12 }} />
    </View>
  );
}

/** PIN oʻrnatish (v2): 1/2 yangi PIN, 2/2 tasdiqlash. */
export function PinSetV2() {
  const { t } = useT();
  const { p } = useTheme();
  const insets = useSafeAreaInsets();
  const [first, setFirst] = useState<string | null>(null);
  const [pin, setPin] = useState("");
  const [error, setError] = useState<string | null>(null);
  const confirming = first !== null;
  useSchemeStatusBar();

  function digit(d: string) {
    const next = pushDigit(pin, d);
    setPin(next);
    setError(null);
    if (!isComplete(next)) return;
    if (!confirming) {
      setFirst(next);
      setPin("");
    } else if (next === first) {
      void savePin(next).then(() => router.replace("/home"));
    } else {
      setFirst(null);
      setPin("");
      setError(t("pin.mismatch"));
    }
  }

  return (
    <View style={[s.root, { backgroundColor: p.bg, paddingTop: insets.top + 40, paddingBottom: insets.bottom + 24 }]}>
      <View style={s.head}>
        <BrandLarge size="md" />
        <Text style={[v2text.section, { color: p.softText, marginTop: 18 }]}>{t(confirming ? "pin.confirmStep" : "pin.setStep")}</Text>
        <Text accessibilityRole="header" style={[s.title, { color: p.text, marginTop: 4 }]}>
          {t(confirming ? "pin.confirmTitle" : "pin.setTitle")}
        </Text>
        <Text style={[v2text.body, { color: p.text2, textAlign: "center" }]}>{t(confirming ? "pin.confirmIntro" : "pin.setIntro")}</Text>
        <View style={{ marginTop: 22, marginBottom: 6 }}>
          <Dots count={pin.length} label={t("pin.progress", { count: pin.length })} />
        </View>
        {error ? (
          <Text accessibilityLiveRegion="polite" style={[v2text.lab, s.msg, { color: p.danger }]}>
            {error}
          </Text>
        ) : null}
      </View>
      <View style={{ flex: 1 }} />
      <KeypadV2 onDigit={digit} onDelete={() => setPin(popDigit(pin))} />
    </View>
  );
}

const s = StyleSheet.create({
  root: { flex: 1, paddingHorizontal: 20 },
  head: { alignItems: "center", gap: 8, paddingHorizontal: 12 },
  title: { fontFamily: font.semibold, fontSize: 22, lineHeight: 28, marginTop: 18, textAlign: "center" },
  msg: { textAlign: "center", fontSize: 13, lineHeight: 18 },
  dots: { flexDirection: "row", justifyContent: "center", gap: 18 },
  dot: { width: 16, height: 16, borderRadius: 8, borderWidth: 2 },
  pad: { flexDirection: "row", flexWrap: "wrap", rowGap: 10, justifyContent: "space-between" },
  key: { width: "31.8%", minHeight: 64, borderRadius: 16, alignItems: "center", justifyContent: "center" },
  keyText: { fontFamily: font.medium, fontSize: 26 },
});
