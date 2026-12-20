import { RefreshControl, ScrollView, Text, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { router } from "expo-router";
import { useT } from "../../i18n";
import { myHistory } from "../../lib/trips";
import { useAsync } from "../../lib/use-async";
import { TripList } from "../../ui/trip-parts";
import { color, space, text } from "../../ui/theme";
import { useTheme } from "../../ui/theme-context";
import { Header } from "../../ui/v2";

/** Tarix: yakunlangan va bekor qilingan reyslar (oxirgi 100 ta). */
export default function History() {
  const { t } = useT();
  const insets = useSafeAreaInsets();
  const history = useAsync(myHistory);
  const { p, newUi } = useTheme();
  return (
    <View style={{ flex: 1, backgroundColor: newUi ? p.bg : undefined }}>
      {/* HV-2: v2 da «Yana» ichidan ochiladi — orqaga «Yana»ga (karta koʻrinishi — HV-7) */}
      {newUi ? (
        <Header title={t("hv.more.history")} back={() => router.navigate("/more")} />
      ) : (
        <View
          style={{
            backgroundColor: color.surface,
            borderBottomWidth: 1,
            borderBottomColor: color.border,
            paddingTop: insets.top + 20,
            paddingHorizontal: 20,
            paddingBottom: 14,
          }}
        >
          <Text style={text.title}>{t("history.title")}</Text>
        </View>
      )}
      <ScrollView
        contentContainerStyle={{ padding: space.lg }}
        refreshControl={<RefreshControl refreshing={history.loading} onRefresh={() => void history.reload()} />}
      >
        <TripList items={history.data ?? []} loading={history.loading} error={!!history.error} retry={() => void history.reload()} />
      </ScrollView>
    </View>
  );
}
