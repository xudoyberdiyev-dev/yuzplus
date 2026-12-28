import { StyleSheet, Text, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { KeyRound } from "lucide-react-native";
import { useT } from "../i18n";
import { Keypad, PinDots } from "../ui/parts";
import { useFrozenNewUi } from "../ui/theme-context";
import { PinSetV2 } from "../ui/pin-v2";
import { usePinSetFlow } from "../ui/use-pin-set";
import { color, space, text } from "../ui/theme";

/** HV-8: «Yangi imkoniyatlar» yoqilgan boʻlsa — v2 koʻrinish, aks holda eski ekran oʻzgarishsiz. */
export default function PinSet() {
  // Ekran ochilgandagi qiymat qotiriladi: refreshMe kalitni oʻzgartirsa ham kiritilayotgan PIN yoʻqolmaydi
  const v2 = useFrozenNewUi();
  if (v2 === null) return null;
  return v2 ? <PinSetV2 /> : <PinSetV1 />;
}

function PinSetV1() {
  const { t } = useT();
  const insets = useSafeAreaInsets();
  const { stage, pin, error, digit, remove, titles } = usePinSetFlow();
  if (!stage || !titles) return null;

  return (
    <View style={[styles.root, { paddingTop: insets.top + 28, paddingBottom: insets.bottom + 28 }]}>
      <Text style={[text.caption, { color: color.primaryButton, fontSize: 12, paddingHorizontal: 20 }]}>{t(titles.step)}</Text>
      <View style={styles.head}>
        <View style={styles.badge}>
          <KeyRound size={30} strokeWidth={1.5} color={color.primaryButton} />
        </View>
        <Text style={[text.titleLg, { textAlign: "center" }]}>{t(titles.title)}</Text>
        <Text style={[text.body, { color: color.textSecondary, textAlign: "center" }]}>{t(titles.intro)}</Text>
      </View>
      <View style={{ marginTop: 36 }}>
        <PinDots count={pin.length} label={t("pin.progress", { count: pin.length })} />
      </View>
      {error ? (
        <Text accessibilityLiveRegion="polite" style={[text.body, { color: color.danger, textAlign: "center", marginTop: space.md }]}>
          {error}
        </Text>
      ) : stage === "current" ? (
        <Text style={[text.caption, { color: color.textSecondary, textAlign: "center", marginTop: space.md }]}>{t("pin.limit")}</Text>
      ) : null}
      <View style={{ flex: 1 }} />
      <Keypad onDigit={digit} onDelete={remove} deleteLabel={t("pin.delete")} />
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: color.background },
  head: { alignItems: "center", gap: 10, paddingHorizontal: 32, paddingTop: 20 },
  badge: { width: 64, height: 64, borderRadius: 32, backgroundColor: color.primarySoft, alignItems: "center", justifyContent: "center" },
});
