import { useEffect, useState } from "react";
import { AppState, StyleSheet, View } from "react-native";
import { router, Stack, usePathname } from "expo-router";
import * as SplashScreen from "expo-splash-screen";
import { setStatusBarStyle } from "expo-status-bar";
import { useFonts, Inter_400Regular, Inter_500Medium, Inter_600SemiBold, Inter_700Bold } from "@expo-google-fonts/inter";
import { SafeAreaProvider } from "react-native-safe-area-context";
import { I18nProvider } from "../i18n";
import { setOnSessionExpired } from "../lib/api";
import { hasSession } from "../lib/auth";
import { clearPin, hasPin } from "../lib/pin-store";
import { normalizeRoute, PUBLIC_ROUTES, routeGuard } from "../lib/lock-core";
import { lockApp, startAutoLock, useAppActive, useUnlocked } from "../lib/lock";
import { flush } from "../lib/queue";
import { flushChat } from "../lib/chat";
import { ThemeProvider, useTheme } from "../ui/theme-context";
import { color } from "../ui/theme";

void SplashScreen.preventAutoHideAsync();

// Token bekor qilingan/eskirgan (masalan, rahbar sessiyalarni tugatdi) — PIN ham oʻchadi, login ekrani.
setOnSessionExpired(() => {
  void clearPin().then(() => {
    lockApp();
    router.replace("/login");
  });
});

export default function RootLayout() {
  const [loaded, error] = useFonts({ Inter_400Regular, Inter_500Medium, Inter_600SemiBold, Inter_700Bold });
  useEffect(() => {
    if (loaded || error) void SplashScreen.hideAsync();
  }, [loaded, error]);
  // Oflayn navbat: har 30 soniyada va ilova ochilganda yuboriladi
  useEffect(() => {
    const timer = setInterval(() => (void flush(), void flushChat()), 30_000);
    const sub = AppState.addEventListener("change", (s) => {
      if (s === "active") (void flush(), void flushChat());
    });
    // Ilova qulfi: fonda 5 daqiqadan ortiq turilsa — qayta PIN (navbat yuborilishiga taʼsir qilmaydi)
    const offLock = startAutoLock();
    return () => {
      clearInterval(timer);
      sub.remove();
      offLock();
    };
  }, []);
  if (!loaded && !error) return null;
  return (
    <SafeAreaProvider>
      <I18nProvider>
        <ThemeProvider>
          <Root />
        </ThemeProvider>
      </I18nProvider>
    </SafeAreaProvider>
  );
}

/** Holat paneli (v2 sarlavhasi uni oqqa almashtiradi) va Stack foni: kalit yoqilganda — mavzu boʻyicha. */
function Root() {
  const { p, newUi } = useTheme();
  // Holat paneli faqat imperativ boshqariladi (komponent qayta chizilganda v2 sarlavhaning oq yozuvini bosib ketmasin)
  useEffect(() => setStatusBarStyle("dark"), []);
  const bg = newUi ? p.bg : color.background;
  const gateCover = useLockGate();
  const active = useAppActive();
  // Fon/inactive: «soʻnggi ilovalar» rasmida maʼlumot koʻrinmasin (FLAG_SECURE native — qoʻshilmagan)
  const cover = gateCover || !active;
  return (
    <View style={{ flex: 1 }}>
      {/* Qopqoq paytida ekran oʻquvchi pastdagi ekranni oʻqimasin */}
      <View
        style={{ flex: 1 }}
        accessibilityElementsHidden={cover}
        importantForAccessibility={cover ? "no-hide-descendants" : "auto"}
      >
        <Stack screenOptions={{ headerShown: false, contentStyle: { backgroundColor: bg } }}>
          {/* Qulf ekrani orqaga surib yopilmaydi; animatsiyasiz — ochilish paytida himoyalangan ekran koʻrinmasin */}
          <Stack.Screen name="pin" options={{ gestureEnabled: false, animation: "none" }} />
        </Stack>
      </View>
      {cover ? <View accessibilityViewIsModal style={[StyleSheet.absoluteFill, { backgroundColor: bg }]} /> : null}
    </View>
  );
}

type GateCheck = { path: string; unlocked: boolean; session: boolean; pin: boolean };

/**
 * Yagona darvoza (har marshrut, ilova havolasi yoki bildirishnoma orqali toʻgʻridan-toʻgʻri ochilganda ham):
 * seans/PIN shu marshrut va qulf holati uchun yangidan oʻqiladi, routeGuard boʻyicha yoʻnaltiriladi.
 * Tekshiruv tugaguncha himoyalangan ekran ustida qopqoq turadi (avval ochilgan seansda — qopqoqsiz, miltillamasin).
 * Qaytaradi: qopqoq kerakmi.
 */
function useLockGate(): boolean {
  const path = normalizeRoute(usePathname());
  const unlocked = useUnlocked();
  const [check, setCheck] = useState<GateCheck | null>(null);
  useEffect(() => {
    let alive = true;
    void Promise.all([hasSession(), hasPin()])
      .then(([session, pin]) => alive && setCheck({ path, unlocked, session, pin }))
      // Oʻqib boʻlmasa — xavfsiz tomonga: seans yoʻq deb hisoblanadi (login)
      .catch(() => alive && setCheck({ path, unlocked, session: false, pin: false }));
    return () => {
      alive = false;
    };
  }, [path, unlocked]);
  const fresh = check !== null && check.path === path && check.unlocked === unlocked ? check : null;
  const target = fresh ? routeGuard(path, fresh.session, fresh.pin, unlocked) : undefined;
  useEffect(() => {
    if (!target) return;
    // PIN ekrani ustiga qoʻyiladi: ochilgach oldingi ekranga (havola, toʻldirilayotgan forma) qaytiladi
    if (target === "/pin") router.push("/pin");
    else router.replace(target);
  }, [target, path]);
  if (target === null || PUBLIC_ROUTES.includes(path) || path === "/pin") return false;
  if (target) return true;
  // Tekshiruv davom etmoqda: oxirgi tekshiruv seans+PIN topgan va hozir ham ochiq boʻlsa — qopqoqsiz
  return !(unlocked && check?.session === true && check.pin);
}
