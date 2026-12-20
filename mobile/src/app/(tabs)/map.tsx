import { StyleSheet, Text, View } from "react-native";
import { router } from "expo-router";
import { MapPinned, Truck } from "lucide-react-native";
import { useT } from "../../i18n";
import { useTheme } from "../../ui/theme-context";
import { Btn, Card, Header, v2text } from "../../ui/v2";

/** HV-2: «Xarita» oʻrni (toʻliq ekran — HV-6). Hozircha manzillar «Reys» ekranidan navigatorda ochiladi. */
export default function MapTab() {
  const { t } = useT();
  const { p } = useTheme();
  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <Header title={t("hv.tabs.map")} />
      <View style={st.body}>
        <Card style={st.card}>
          <View style={[st.icon, { backgroundColor: p.soft }]}>
            <MapPinned size={28} strokeWidth={1.5} color={p.softText} />
          </View>
          <Text style={[v2text.strong, { color: p.text }]}>{t("hv.soon.title")}</Text>
          <Text style={[v2text.body, { color: p.text2, textAlign: "center" }]}>{t("hv.soon.map")}</Text>
          <Btn label={t("hv.soon.openTrip")} icon={Truck} onPress={() => router.navigate("/home")} style={{ alignSelf: "stretch", marginTop: 6 }} />
        </Card>
      </View>
    </View>
  );
}

const st = StyleSheet.create({
  body: { padding: 16 },
  card: { alignItems: "center", gap: 8, paddingVertical: 24 },
  icon: { width: 56, height: 56, borderRadius: 16, alignItems: "center", justifyContent: "center" },
});
