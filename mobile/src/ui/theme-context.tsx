import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { AppState, useColorScheme } from "react-native";
import * as SecureStore from "expo-secure-store";
import { getMe } from "../lib/session";
import { refreshMe } from "../lib/auth";
import { hasNewUi } from "../lib/features";
import { effectiveScheme, palettes, parseThemePref, type Palette, type ThemePref } from "./palette";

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
  /** Kirish/maʼlumot yangilangandan keyin kalitni qayta oʻqish (force=false — 5 daqiqada bir marta) */
  refreshFeatures: (force?: boolean) => void;
};

const Ctx = createContext<ThemeValue | null>(null);

export function ThemeProvider({ children }: { children: ReactNode }) {
  const system = useColorScheme();
  const [pref, setPrefState] = useState<ThemePref>(savedPref);
  const [newUi, setNewUi] = useState(false);

  // Avval telefondagi nusxa (tez), keyin serverdan (kalitni egasi yoqqan/oʻchirgan boʻlishi mumkin).
  // Ketma-ket: telefondagi nusxa serverdan kelgan yangisining ustiga yozilmasin.
  const lastRemote = useRef(0);
  const refreshFeatures = useCallback((force = true) => {
    void (async () => {
      setNewUi(hasNewUi(await getMe()));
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
    return () => sub.remove();
  }, [refreshFeatures]);

  const setPref = useCallback((v: ThemePref) => {
    setPrefState(v);
    void SecureStore.setItemAsync(PREF_KEY, v).catch(() => undefined);
  }, []);

  const value = useMemo<ThemeValue>(() => {
    const scheme = effectiveScheme(newUi, pref, system);
    return { p: palettes[scheme], scheme, pref, setPref, newUi, refreshFeatures };
  }, [newUi, pref, system, setPref, refreshFeatures]);

  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useTheme(): ThemeValue {
  const v = useContext(Ctx);
  if (!v) throw new Error("useTheme: ThemeProvider yoʻq");
  return v;
}
