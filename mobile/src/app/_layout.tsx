import { useEffect } from "react";
import { AppState } from "react-native";
import { router, Stack } from "expo-router";
import * as SplashScreen from "expo-splash-screen";
import { StatusBar } from "expo-status-bar";
import { useFonts, Inter_400Regular, Inter_500Medium, Inter_600SemiBold, Inter_700Bold } from "@expo-google-fonts/inter";
import { SafeAreaProvider } from "react-native-safe-area-context";
import { I18nProvider } from "../i18n";
import { setOnSessionExpired } from "../lib/api";
import { clearPin } from "../lib/pin-store";
import { flush } from "../lib/queue";
import { flushChat } from "../lib/chat";
import { ThemeProvider } from "../ui/theme-context";
import { color } from "../ui/theme";

void SplashScreen.preventAutoHideAsync();

// Token bekor qilingan/eskirgan (masalan, rahbar sessiyalarni tugatdi) — PIN ham oʻchadi, login ekrani.
setOnSessionExpired(() => {
  void clearPin().then(() => router.replace("/login"));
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
    return () => {
      clearInterval(timer);
      sub.remove();
    };
  }, []);
  if (!loaded && !error) return null;
  return (
    <SafeAreaProvider>
      <I18nProvider>
        <ThemeProvider>
          {/* Ildiz (holat paneli, Stack foni) eski koʻrinishda qoladi; tungi mavzu faqat v2 ekranlar ichida (HV-2 dan). */}
          <StatusBar style="dark" />
          <Stack screenOptions={{ headerShown: false, contentStyle: { backgroundColor: color.background } }} />
        </ThemeProvider>
      </I18nProvider>
    </SafeAreaProvider>
  );
}

