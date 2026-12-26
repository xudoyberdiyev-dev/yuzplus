import { useEffect, useState } from "react";
import { Alert, StyleSheet, Text, View } from "react-native";
import { Send, Trash2, TriangleAlert } from "lucide-react-native";
import { useT } from "../i18n";
import { claimOrphans } from "../lib/auth";
import { discardOrphanItems, orphansCount, subscribe } from "../lib/queue";
import { useTheme } from "./theme-context";
import { Btn, v2text } from "./v2";

/**
 * Kirgandan keyin: sessiyasiz koʻchirishda egasi aniqlanmagan yozuvlar (ilova yangilanishidan oldin saqlangan) boʻlsa —
 * xodim ularni oʻziniki deb yuboradi yoki tasdiq bilan oʻchiradi. Boshqa xodimga bogʻlangan yozuvlar bu yerda koʻrinmaydi
 * (ular faqat oʻsha xodim nomidan yuboriladi).
 */
export function OrphansBanner() {
  const { t } = useT();
  const { p } = useTheme();
  const [count, setCount] = useState(0);
  const [busy, setBusy] = useState<"claim" | "discard" | null>(null);
  const [error, setError] = useState(false);
  useEffect(() => {
    let live = true;
    const update = () => void orphansCount().then((n) => live && setCount(n));
    update();
    const off = subscribe(update);
    return () => {
      live = false;
      off();
    };
  }, []);
  if (count === 0) return null;

  const run = async (kind: "claim" | "discard", fn: () => Promise<unknown>) => {
    setBusy(kind);
    setError(false);
    try {
      await fn();
    } catch {
      setError(true);
    } finally {
      setBusy(null);
      setCount(await orphansCount());
    }
  };
  const discard = () =>
    Alert.alert(t("orphans.confirmTitle"), t("orphans.confirmBody", { count }), [
      { text: t("orphans.cancel"), style: "cancel" },
      { text: t("orphans.discard"), style: "destructive", onPress: () => void run("discard", discardOrphanItems) },
    ]);

  return (
    <View style={[st.box, { backgroundColor: p.card, borderColor: p.warn }]} accessibilityLiveRegion="polite">
      <View style={st.row}>
        <TriangleAlert size={20} strokeWidth={1.5} color={p.warn} />
        <Text style={[v2text.strong, { color: p.text, flex: 1 }]}>{t("orphans.title", { count })}</Text>
      </View>
      <Text style={[v2text.lab, { color: p.text2, fontSize: 13 }]}>{t("orphans.hint")}</Text>
      {error ? <Text style={[v2text.lab, { color: p.danger, fontSize: 13 }]}>{t("orphans.error")}</Text> : null}
      <Btn label={t("orphans.claim")} icon={Send} loading={busy === "claim"} disabled={busy !== null} onPress={() => void run("claim", claimOrphans)} />
      <Btn variant="secondary" label={t("orphans.discard")} icon={Trash2} loading={busy === "discard"} disabled={busy !== null} onPress={discard} />
    </View>
  );
}

const st = StyleSheet.create({
  box: { position: "absolute", left: 16, right: 16, bottom: 16, gap: 10, borderRadius: 16, borderWidth: 1, padding: 16 },
  row: { flexDirection: "row", alignItems: "center", gap: 8 },
});
