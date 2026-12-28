import { useCallback, useState, type ReactNode } from "react";
import { KeyboardAvoidingView, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
import { router, useFocusEffect } from "expo-router";
import { setStatusBarStyle } from "expo-status-bar";
import Constants from "expo-constants";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Eye, EyeOff, Info, KeyRound, Lock, UserRound, type LucideIcon } from "lucide-react-native";
import { LOCALES, useT, type MessageKey } from "../i18n";
import { login, LoginError, loginWithNewPassword } from "../lib/auth";
import { newPasswordProblem } from "../lib/password-rules";
import { LOGIN_ERROR, PASSWORD_PROBLEM } from "../lib/login-messages";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { BrandLarge, Btn, Card, Segmented, v2text } from "./v2";

// HV-8 «Kirish» v2 (dizayn: design/haydovchi-v2/gen.py → «# 01 Kirish»). Mantiq eski ekran (src/app/login.tsx → LoginV1)
// bilan AYNAN bir xil: login + parol, vaqtinchalik parolda shu yerda yangi parol, keyin PIN oʻrnatish.
// Dizayndagi telefon raqami + SMS kod API’da yoʻq — login/parol maydonlari shu uslubda.

function Field({ id, label, icon: Icon, children, right }: { id: string; label: string; icon: LucideIcon; children: ReactNode; right?: ReactNode }) {
  const { p } = useTheme();
  return (
    <View style={{ gap: 6 }}>
      <Text nativeID={id} style={[v2text.lab, { color: p.text2 }]}>
        {label}
      </Text>
      <View style={[s.field, { backgroundColor: p.card, borderColor: p.line }]}>
        <Icon size={18} strokeWidth={1.5} color={p.text2} />
        {children}
        {right}
      </View>
    </View>
  );
}

export function LoginV2() {
  const { t, locale, setLocale } = useT();
  const { p } = useTheme();
  const insets = useSafeAreaInsets();
  const [user, setUser] = useState("");
  const [pass, setPass] = useState("");
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Vaqtinchalik parol: shu ekranning oʻzida yangi parol oʻrnatiladi
  const [changing, setChanging] = useState(false);
  const [next, setNext] = useState("");
  const [repeat, setRepeat] = useState("");

  // HV-1: yangi kirishdan keyin «Yangi imkoniyatlar» kaliti qayta oʻqiladi
  const { refreshFeatures } = useTheme();

  // Toʻq sarlavha — holat paneli yozuvi oq; ekrandan chiqilganda eski (qora) holat
  useFocusEffect(
    useCallback(() => {
      setStatusBarStyle("light");
      return () => setStatusBarStyle("dark");
    }, []),
  );

  async function submit() {
    if (!user.trim() || !pass) return setError(t("login.required"));
    setBusy(true);
    setError(null);
    try {
      await login(user.trim(), pass);
      refreshFeatures();
      router.replace("/pin-set");
    } catch (e) {
      const err = e instanceof LoginError ? e : new LoginError("network");
      if (err.kind === "passwordChange") {
        setChanging(true);
        setNext("");
        setRepeat("");
      } else {
        setError(err.detail ?? t(LOGIN_ERROR[err.kind]));
      }
    } finally {
      setBusy(false);
    }
  }

  async function submitNew() {
    const problem = newPasswordProblem(next, repeat, pass);
    if (problem) return setError(t(PASSWORD_PROBLEM[problem]));
    setBusy(true);
    setError(null);
    try {
      await loginWithNewPassword(user.trim(), pass, next);
      refreshFeatures();
      router.replace("/pin-set");
    } catch (e) {
      const err = e instanceof LoginError ? e : new LoginError("network");
      setError(err.detail ?? t(LOGIN_ERROR[err.kind]));
    } finally {
      setBusy(false);
    }
  }

  function back() {
    setChanging(false);
    setPass("");
    setError(null);
  }

  const inputStyle = [s.input, { color: p.text }];
  const eye = (
    <Pressable accessibilityRole="button" accessibilityLabel={t(show ? "login.hidePassword" : "login.showPassword")} onPress={() => setShow(!show)} hitSlop={12} style={s.eye}>
      {show ? <EyeOff size={20} strokeWidth={1.5} color={p.text2} /> : <Eye size={20} strokeWidth={1.5} color={p.text2} />}
    </Pressable>
  );
  const errorText = error ? (
    <Text accessibilityLiveRegion="polite" style={[v2text.body, { color: p.danger }]}>
      {error}
    </Text>
  ) : null;

  return (
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: p.bg }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <ScrollView contentContainerStyle={{ flexGrow: 1 }} keyboardShouldPersistTaps="handled">
        <View style={[s.hero, { backgroundColor: p.head, paddingTop: insets.top + 40 }]}>
          <BrandLarge onHead />
          <Text accessibilityRole="header" style={[s.title, { color: p.headText }]}>
            {t("login.title")}
          </Text>
          <Text style={[s.intro, { color: p.headText2 }]}>{t("login.intro")}</Text>
        </View>
        <View style={[s.body, { paddingBottom: insets.bottom + 20 }]}>
          {changing ? (
            <>
              <Card style={{ backgroundColor: p.infoBg, borderColor: p.infoBg, flexDirection: "row", gap: 10 }}>
                <Info size={18} strokeWidth={1.5} color={p.info} />
                <Text style={[v2text.body, { color: p.info, flex: 1, fontSize: 14 }]}>{t("login.passwordChange")}</Text>
              </Card>
              <Field id="np2" label={t("login.newPassword")} icon={KeyRound} right={eye}>
                <TextInput accessibilityLabelledBy="np2" value={next} onChangeText={setNext} secureTextEntry={!show} autoComplete="password-new" style={inputStyle} />
              </Field>
              <Text style={[v2text.lab, { color: p.text2, marginTop: -6 }]}>{t("login.passwordRules")}</Text>
              <Field id="rp2" label={t("login.repeatPassword")} icon={KeyRound}>
                <TextInput
                  accessibilityLabelledBy="rp2"
                  value={repeat}
                  onChangeText={setRepeat}
                  secureTextEntry={!show}
                  autoComplete="password-new"
                  onSubmitEditing={() => void submitNew()}
                  style={inputStyle}
                />
              </Field>
              {errorText}
              <Btn label={t("login.saveAndEnter")} loading={busy} onPress={() => void submitNew()} style={{ marginTop: 4 }} />
              <Btn variant="ghost" label={t("login.back")} onPress={back} />
            </>
          ) : (
            <>
              <Field id="lg2" label={t("login.login")} icon={UserRound}>
                <TextInput
                  accessibilityLabelledBy="lg2"
                  value={user}
                  onChangeText={setUser}
                  autoCapitalize="none"
                  autoCorrect={false}
                  autoComplete="username"
                  style={inputStyle}
                />
              </Field>
              <Field id="pw2" label={t("login.password")} icon={Lock} right={eye}>
                <TextInput accessibilityLabelledBy="pw2" value={pass} onChangeText={setPass} secureTextEntry={!show} autoComplete="password" onSubmitEditing={() => void submit()} style={inputStyle} />
              </Field>
              {errorText}
              <Btn label={t("login.submit")} loading={busy} onPress={() => void submit()} style={{ marginTop: 4 }} />
              <Text style={[v2text.lab, { color: p.text2, textAlign: "center", lineHeight: 18 }]}>{t("login.forgot")}</Text>
            </>
          )}
          <View style={{ flex: 1, minHeight: 24 }} />
          <Segmented value={locale} options={LOCALES.map((l) => ({ value: l, label: t(`lang.${l}` as MessageKey) }))} onChange={setLocale} />
          <Text style={[v2text.lab, { color: p.text2, textAlign: "center" }]}>{t("app.version", { version: Constants.expoConfig?.version ?? "1.0.0" })}</Text>
        </View>
      </ScrollView>
    </KeyboardAvoidingView>
  );
}

const s = StyleSheet.create({
  hero: { paddingHorizontal: 24, paddingBottom: 36, alignItems: "flex-start", gap: 14 },
  title: { fontFamily: font.semibold, fontSize: 28, lineHeight: 34, marginTop: 10 },
  intro: { fontFamily: font.regular, fontSize: 14, lineHeight: 21 },
  body: { flex: 1, paddingHorizontal: 20, paddingTop: 24, gap: 12 },
  field: { minHeight: 52, borderWidth: 1, borderRadius: 12, paddingLeft: 14, paddingRight: 4, flexDirection: "row", alignItems: "center", gap: 10 },
  input: { flex: 1, fontFamily: font.regular, fontSize: 16, paddingVertical: 12 },
  eye: { minWidth: 44, minHeight: 44, alignItems: "center", justifyContent: "center" },
});
