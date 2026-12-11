import { useEffect } from "react";
import { Tabs } from "expo-router";
import { CalendarClock, MessageCircle, Truck, UserRound, Wallet } from "lucide-react-native";
import * as Notifications from "expo-notifications";
import { router } from "expo-router";
import { useT } from "../../i18n";
import { registerPush } from "../../lib/push";
import { color, font } from "../../ui/theme";

/** Pastki menyu (dizayn: Reys · Chat · Xarajatlar · Tarix · Profil; T8-1, CHT-6). */
export default function TabsLayout() {
  const { t } = useT();
  // HD1: kirgan haydovchi — push tokeni (bir marta, ekran ochilganda)
  useEffect(() => {
    void registerPush();
    // CHT-6: chat bildirishnomasi bosilsa — suhbat ochiladi
    const sub = Notifications.addNotificationResponseReceivedListener((r) => {
      const link = (r.notification.request.content.data as { link?: string } | undefined)?.link ?? "";
      const m = /\/messages\?thread=(\d+)/.exec(link);
      if (m) router.push(`/chat/${m[1]}`);
    });
    return () => sub.remove();
  }, []);
  return (
    <Tabs
      screenOptions={{
        headerShown: false,
        tabBarActiveTintColor: color.primaryButton,
        tabBarInactiveTintColor: color.textSecondary,
        tabBarLabelStyle: { fontFamily: font.semibold, fontSize: 12 },
        tabBarStyle: { backgroundColor: color.surface, borderTopColor: color.border, minHeight: 64 },
        sceneStyle: { backgroundColor: color.background },
      }}
    >
      <Tabs.Screen name="home" options={{ title: t("tabs.trip"), tabBarIcon: ({ color: c }) => <Truck size={24} strokeWidth={1.5} color={c} /> }} />
      <Tabs.Screen name="chat" options={{ title: t("tabs.chat"), tabBarIcon: ({ color: c }) => <MessageCircle size={24} strokeWidth={1.5} color={c} /> }} />
      <Tabs.Screen name="spend" options={{ title: t("tabs.expenses"), tabBarIcon: ({ color: c }) => <Wallet size={24} strokeWidth={1.5} color={c} /> }} />
      <Tabs.Screen name="history" options={{ title: t("tabs.history"), tabBarIcon: ({ color: c }) => <CalendarClock size={24} strokeWidth={1.5} color={c} /> }} />
      <Tabs.Screen name="profile" options={{ title: t("tabs.profile"), tabBarIcon: ({ color: c }) => <UserRound size={24} strokeWidth={1.5} color={c} /> }} />
    </Tabs>
  );
}
