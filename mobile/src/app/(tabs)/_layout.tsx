import { useEffect } from "react";
import type { ColorValue } from "react-native";
import { Tabs } from "expo-router";
import { CalendarClock, Ellipsis, Map as MapIcon, MessageCircle, Truck, UserRound, Wallet } from "lucide-react-native";
import * as Notifications from "expo-notifications";
import { router } from "expo-router";
import { useT } from "../../i18n";
import { registerPush } from "../../lib/push";
import { useArrivalReminder } from "../../lib/arrival";
import { openWhenUnlocked } from "../../lib/lock";
import { color, font } from "../../ui/theme";
import { useTheme } from "../../ui/theme-context";

/**
 * Pastki menyu (dizayn: Reys · Chat · Xarajatlar · Tarix · Profil; T8-1, CHT-6).
 * HV-2: «Yangi imkoniyatlar» yoqilganda — Reys · Xarita · Xarajat · Chat · Yana (Tarix va Profil «Yana» ichida).
 */
export default function TabsLayout() {
  const { t } = useT();
  const { p, newUi } = useTheme();
  // HD1: kirgan haydovchi — push tokeni (bir marta, ekran ochilganda)
  useEffect(() => {
    void registerPush();
    // CHT-6: chat bildirishnomasi bosilsa — suhbat ochiladi
    const open = (r: Notifications.NotificationResponse) => {
      const data = r.notification.request.content.data as { link?: string; stopId?: number; tripId?: number } | undefined;
      // HV-9: «… yonidasiz» eslatmasi — manzil ochiladi
      if (typeof data?.stopId === "number" && typeof data.tripId === "number") {
        const params = { id: String(data.stopId), trip: String(data.tripId) };
        // Qulf paytida — PIN ustiga ikkinchi PIN qoʻyilmaydi: ochilgandan keyin
        openWhenUnlocked(() => router.push({ pathname: "/stop/[id]", params }));
        return;
      }
      const link = data?.link ?? "";
      const m = /\/messages\?thread=(\d+)/.exec(link);
      const id = m?.[1];
      if (id) openWhenUnlocked(() => router.push(`/chat/${id}`));
    };
    const sub = Notifications.addNotificationResponseReceivedListener(open);
    // Ilova bildirishnoma bosilib (yopiq holatdan) ochilgan boʻlsa — oʻsha javob ham ishlanadi (bir marta)
    void Notifications.getLastNotificationResponseAsync()
      .then((r) => {
        if (r) {
          open(r);
          void Notifications.clearLastNotificationResponseAsync?.();
        }
      })
      .catch(() => undefined);
    return () => sub.remove();
  }, []);
  // HV-9: oʻz vaqtida belgilash eslatmasi — faqat «Yangi imkoniyatlar» yoqilganda
  useArrivalReminder(newUi);
  const icon = (Icon: typeof Truck) =>
    function TabIcon({ color: c }: { color: ColorValue }) {
      return <Icon size={24} strokeWidth={1.5} color={c} />;
    };
  const hidden = { href: null } as const;
  if (newUi)
    return (
      <Tabs
        // «Tarix» «Yana» ichidan ochiladi — Android «orqaga» tugmasi ham «Yana» ga qaytarsin
        backBehavior="history"
        screenOptions={{
          headerShown: false,
          tabBarActiveTintColor: p.accent,
          tabBarInactiveTintColor: p.text2,
          tabBarLabelStyle: { fontFamily: font.semibold, fontSize: 12 },
          tabBarStyle: { backgroundColor: p.card, borderTopColor: p.line, minHeight: 64 },
          sceneStyle: { backgroundColor: p.bg },
        }}
      >
        <Tabs.Screen name="home" options={{ title: t("hv.tabs.trip"), tabBarIcon: icon(Truck) }} />
        <Tabs.Screen name="map" options={{ title: t("hv.tabs.map"), tabBarIcon: icon(MapIcon) }} />
        <Tabs.Screen name="spend" options={{ title: t("hv.tabs.spend"), tabBarIcon: icon(Wallet) }} />
        <Tabs.Screen name="chat" options={{ title: t("hv.tabs.chat"), tabBarIcon: icon(MessageCircle) }} />
        <Tabs.Screen name="more" options={{ title: t("hv.tabs.more"), tabBarIcon: icon(Ellipsis) }} />
        <Tabs.Screen name="history" options={{ ...hidden, title: t("hv.more.history") }} />
        <Tabs.Screen name="profile" options={hidden} />
      </Tabs>
    );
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
      <Tabs.Screen
        name="history"
        options={{ title: t("tabs.history"), tabBarIcon: ({ color: c }) => <CalendarClock size={24} strokeWidth={1.5} color={c} /> }}
      />
      <Tabs.Screen name="profile" options={{ title: t("tabs.profile"), tabBarIcon: ({ color: c }) => <UserRound size={24} strokeWidth={1.5} color={c} /> }} />
      <Tabs.Screen name="map" options={hidden} />
      <Tabs.Screen name="more" options={hidden} />
    </Tabs>
  );
}
