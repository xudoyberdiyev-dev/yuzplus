import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { Appearance, AppState, useColorScheme } from "react-native";
import * as SecureStore from "expo-secure-store";
import * as SystemUI from "expo-system-ui";
import { getMe, onSessionChange } from "../lib/session";
import { refreshMe } from "../lib/auth";
import { hasNewUi } from "../lib/features";
import { appearanceOverride, effectiveScheme, palettes, parseThemePref, type Palette, type ThemePref } from "./palette";

// HV-1: v2 mavzusi (kunduzgi/tungi) va «Yangi imkoniyatlar» kaliti — butun ilova uchun bitta kontekst.
const PREF_KEY = "yuzplus.theme";
const REMOTE_EVERY_MS = 5 * 60_000;

function savedPref(): ThemePref {
  try {
    return parseThemePref(SecureStore.getItem(PREF_KEY));
  } catch {
    return "system";
  }
}

type ThemeValue = {
  /** Amaldagi palitra */
  p: Palette;
  scheme: "light" | "dark";
  pref: ThemePref;
  setPref: (v: ThemePref) => void;
  /** v2 koʻrinish yoqilganmi (me.features → new_features) */
  newUi: boolean;
  /** Kalit telefondagi nusxadan kamida bir marta oʻqildimi (HV-8: shungacha newUi — boshlangʻich false) */
  featuresReady: boolean;
  /** Kirish/maʼlumot yangilangandan keyin kalitni qayta oʻqish (force=false — 5 daqiqada bir marta) */
  refreshFeatures: (force?: boolean) => void;
};

const Ctx = createContext<ThemeValue | null>(null);

export function ThemeProvider({ children }: { children: ReactNode }) {
  const system = useColorScheme();
  const [pref, setPrefState] = useState<ThemePref>(savedPref);
  const [newUi, setNewUi] = useState(false);
  const [featuresReady, setFeaturesReady] = useState(false);

  // Avval telefondagi nusxa (tez), keyin serverdan (kalitni egasi yoqqan/oʻchirgan boʻlishi mumkin).
  // Ketma-ket: telefondagi nusxa serverdan kelgan yangisining ustiga yozilmasin.
  const lastRemote = useRef(0);
  const refreshFeatures = useCallback((force = true) => {
    void (async () => {
      try {
        setNewUi(hasNewUi(await getMe()));
      } catch {
        // Telefondagi nusxani oʻqib boʻlmadi — serverdan oʻqishga oʻtamiz
      } finally {
        setFeaturesReady(true);
      }
      // Ilova har faollashganda (kamera/galereyadan qaytish ham) emas — 5 daqiqada bir marta
      if (!force && Date.now() - lastRemote.current < REMOTE_EVERY_MS) return;
      lastRemote.current = Date.now();
      const me = await refreshMe();
      if (me) setNewUi(hasNewUi(me));
    })();
  }, []);
  useEffect(() => {
    refreshFeatures();
    const sub = AppState.addEventListener("change", (st) => {
      if (st === "active") refreshFeatures(false);
    });
    // HV-2: chiqish/boshqa haydovchi kirishi — kalit telefondagi nusxadan darhol qayta oʻqiladi
    const off = onSessionChange(() => void getMe().then((me) => setNewUi(hasNewUi(me))));
    return () => {
      sub.remove();
      off();
    };
  }, [refreshFeatures]);

  // HV-2: ilova koʻrinishi (app.json: automatic). Kalit oʻchiq — doim kunduzgi (eski ilova oʻzgarmaydi);
  // yoqilgan — tanlov boʻyicha (tizim dialoglari, klaviatura ham shunga ergashadi).
  useEffect(() => {
    try {
      Appearance.setColorScheme(appearanceOverride(newUi, pref));
    } catch {
      // eski Android — eʼtiborsiz
    }
  }, [newUi, pref]);

  const setPref = useCallback((v: ThemePref) => {
    setPrefState(v);
    void SecureStore.setItemAsync(PREF_KEY, v).catch(() => undefined);
  }, []);

  const bg = palettes[effectiveScheme(newUi, pref, system)].bg;
  useEffect(() => {
    void SystemUI.setBackgroundColorAsync(bg).catch(() => undefined);
  }, [bg]);

  const value = useMemo<ThemeValue>(() => {
    const scheme = effectiveScheme(newUi, pref, system);
    return { p: palettes[scheme], scheme, pref, setPref, newUi, featuresReady, refreshFeatures };
  }, [newUi, featuresReady, pref, system, setPref, refreshFeatures]);

  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useTheme(): ThemeValue {
  const v = useContext(Ctx);
  if (!v) throw new Error("useTheme: ThemeProvider yoʻq");
  return v;
}

/**
 * HV-8: ekran ochilgandagi kalit qiymati — qotiriladi (keyin refreshMe/kirish kalitni oʻzgartirsa, ekran V1↔V2 almashib
 * kiritilgan PIN/parol yoʻqolmasin). Telefondagi nusxa hali oʻqilmagan boʻlsa — null (bir lahza), oʻqilgach qotiriladi.
 */
export function useFrozenNewUi(): boolean | null {
  const { newUi, featuresReady } = useTheme();
  const [frozen, setFrozen] = useState<boolean | null>(featuresReady ? newUi : null);
  useEffect(() => {
    if (frozen === null && featuresReady) setFrozen(newUi);
  }, [frozen, featuresReady, newUi]);
  return frozen;
}
