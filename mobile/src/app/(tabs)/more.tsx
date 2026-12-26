import { useEffect, useState } from "react";
import { ScrollView, StyleSheet, Text, View } from "react-native";
import { router } from "expo-router";
import Constants from "expo-constants";
import { CalendarClock, ChevronRight, CloudCheck, CloudOff, KeyRound, Languages, LifeBuoy, LogOut, MoonStar } from "lucide-react-native";
import { LOCALES, useT, type MessageKey } from "../../i18n";
import { logout } from "../../lib/auth";
import { confirmLogout } from "../../ui/confirm-logout";
import { readJson } from "../../lib/queue";
import { getMe, type Me } from "../../lib/session";
import { myHistory } from "../../lib/trips";
import type { TripDetail } from "../../lib/trip-view";
import { useQueueInfo } from "../../lib/use-queue";
import { initials } from "../../lib/format";
import { font } from "../../ui/theme";
import { THEME_PREFS, type ThemePref } from "../../ui/palette";
import { useTheme } from "../../ui/theme-context";
import { Card, Chip, Header, ListRow, Segmented, v2text } from "../../ui/v2";

const THEME_LABEL: Record<ThemePref, MessageKey> = { system: "hv.more.themeSystem", light: "hv.more.themeLight", dark: "hv.more.themeDark" };

/** HV-2: «Yana» (dizayn 13): profil, tarix, yuborish navbati, PIN, til, tungi rejim, yordam, chiqish. */
export default function More() {
  const { t, locale, setLocale } = useT();
  const { p, pref, setPref } = useTheme();
  const queue = useQueueInfo();
  const [me, setMe] = useState<Me | null>(null);
  const [plate, setPlate] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    void getMe().then(setMe);
    // Mashina: joriy reys (telefondagi nusxa), boʻlmasa — oxirgi reys
    void readJson<TripDetail | null>("reys.json", null).then(async (trip) => {
      if (trip?.plateNumber) return setPlate(trip.plateNumber);
      try {
        setPlate((await myHistory())[0]?.plateNumber ?? null);
      } catch {
        // internet yoʻq — mashina koʻrsatilmaydi
      }
    });
  }, []);
  const chevron = <ChevronRight size={18} strokeWidth={1.5} color={p.text2} />;
  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <Header title={t("hv.more.title")} />
      <ScrollView contentContainerStyle={st.body}>
        <Card style={st.me}>
          <View style={[st.avatar, { backgroundColor: p.soft }]}>
            <Text style={[st.avatarText, { color: p.softText }]}>{initials(me?.fullName)}</Text>
          </View>
          <View style={{ flex: 1 }}>
            <Text style={[st.name, { color: p.text }]}>{me?.fullName ?? ""}</Text>
            <Text style={[v2text.lab, { color: p.text2 }]}>{me?.role.name ?? ""}</Text>
            {plate ? <Text style={[v2text.lab, { color: p.text2 }]}>{t("hv.more.vehicle", { plate })}</Text> : null}
          </View>
        </Card>

        <Card style={st.group}>
          <ListRow
            icon={CalendarClock}
            title={t("hv.more.history")}
            sub={t("hv.more.historySub")}
            right={chevron}
            onPress={() => router.navigate("/history")}
          />
          <ListRow
            icon={queue.count > 0 ? CloudOff : CloudCheck}
            title={t("hv.more.queue")}
            right={
              queue.count > 0 ? (
                <Chip tone="warn" label={t("hv.more.queueCount", { count: queue.count })} />
              ) : (
                <Chip tone="ok" label={t("hv.more.queueEmpty")} />
              )
            }
          />
          <ListRow icon={KeyRound} title={t("hv.more.pin")} right={chevron} onPress={() => router.push("/pin-set")} />
        </Card>

        <Card style={st.group}>
          <ListRow icon={Languages} title={t("hv.more.language")} />
          <Segmented value={locale} options={LOCALES.map((l) => ({ value: l, label: t(`lang.${l}` as MessageKey) }))} onChange={setLocale} />
          <View style={{ height: 8 }} />
          <ListRow icon={MoonStar} title={t("hv.more.theme")} />
          <Segmented value={pref} options={THEME_PREFS.map((v) => ({ value: v, label: t(THEME_LABEL[v]) }))} onChange={setPref} />
          <View style={{ height: 4 }} />
          <ListRow icon={LifeBuoy} title={t("hv.more.help")} sub={t("hv.more.helpSub")} right={chevron} onPress={() => router.navigate("/chat")} />
        </Card>

        <Card style={st.group}>
          <ListRow
            icon={LogOut}
            title={t("hv.more.logout")}
            sub={t("hv.more.logoutHint")}
            danger
            disabled={busy}
            onPress={() => {
              setBusy(true);
              void confirmLogout(
                {
                  title: t("profile.unsentTitle"),
                  body: (count) => t("profile.unsentBody", { count }),
                  confirm: t("profile.unsentConfirm"),
                  cancel: t("profile.unsentCancel"),
                },
                () => void logout({ wipe: true }).then(() => router.replace("/login")),
                () => setBusy(false),
              );
            }}
          />
        </Card>
        <Text style={[v2text.lab, { color: p.text2, textAlign: "center" }]}>
          100+ {t("hv.brand")} · {appVersion()}
        </Text>
      </ScrollView>
    </View>
  );
}

/** «1.0.0 (#79)» — #N = yigʻish raqami (versionCode). */
function appVersion(): string {
  const v = Constants.expoConfig?.version ?? "1.0.0";
  const code = Constants.expoConfig?.android?.versionCode;
  return code && code > 1 ? `${v} (#${code})` : v;
}

const st = StyleSheet.create({
  body: { padding: 16, gap: 10, paddingBottom: 24 },
  me: { flexDirection: "row", alignItems: "center", gap: 12, padding: 14 },
  avatar: { width: 52, height: 52, borderRadius: 26, alignItems: "center", justifyContent: "center" },
  avatarText: { fontFamily: font.bold, fontSize: 18 },
  name: { fontFamily: font.semibold, fontSize: 16, lineHeight: 22 },
  group: { paddingVertical: 4 },
});
