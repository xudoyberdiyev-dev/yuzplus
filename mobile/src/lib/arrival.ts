// HV-9: «<Mijoz> yonidasiz — yetkazdingizmi?» eslatmasi. Faqat ilova ochiq paytda (fon kuzatuvi yoʻq — batareya va
// Android fon-joylashuv ruxsati talab qilinmaydi). Joylashuv ruxsati berilmagan boʻlsa jim turadi (ruxsat bu yerda soʻralmaydi).
import { useEffect } from "react";
import { AppState, Platform } from "react-native";
import * as Location from "expo-location";
import * as Notifications from "expo-notifications";
import { useT } from "../i18n";
import { INITIAL, arrivalTargets, step, type DwellState } from "./arrival-core";
import { cachedTrip } from "./trip-source";

const RECHECK_MS = 60_000;

export function useArrivalReminder(enabled: boolean): void {
  const { t } = useT();
  useEffect(() => {
    if (!enabled) return;
    let alive = true;
    let state: DwellState = INITIAL;
    let watch: Location.LocationSubscription | null = null;

    const stopWatch = () => {
      watch?.remove();
      watch = null;
    };

    let last: Location.LocationObject | null = null;

    // Joyida turganda yangi nuqta kelmasligi mumkin — taymer oxirgi nuqtani ham qayta baholaydi
    let evaluating = false;
    const evaluate = async () => {
      const p = last;
      if (!p || evaluating) return;
      evaluating = true;
      try {
        const trip = await cachedTrip();
        const targets = arrivalTargets(trip);
        if (!alive || !trip || targets.length === 0) return;
        const r = step(state, trip.id, targets, { lat: p.coords.latitude, lng: p.coords.longitude, accuracy: p.coords.accuracy }, Date.now());
        state = r.state;
        if (!r.remind) return;
        await Notifications.scheduleNotificationAsync({
          content: {
            title: t("hv.remind.title", { customer: r.remind.customer }),
            body: t("hv.remind.body"),
            data: { stopId: r.remind.id, tripId: trip.id },
          },
          // Android: «default» kanali (push.ts, HIGH) — ekranda banner chiqsin
          trigger: Platform.OS === "android" ? { channelId: "default" } : null,
        });
      } catch {
        // eslatma ixtiyoriy — ilova ishini toʻxtatmaydi
      } finally {
        evaluating = false;
      }
    };

    // Reys yoʻlda va belgilanmagan nuqtali bekat bor boʻlsa — kuzatuv; aks holda toʻxtatiladi (batareya)
    const check = async () => {
      try {
        const perm = await Location.getForegroundPermissionsAsync();
        const need = perm.granted && AppState.currentState === "active" && arrivalTargets(await cachedTrip()).length > 0;
        if (!alive) return;
        if (!need) {
          // fonda yoki ruxsat olingan — qaytganda eski «turgan vaqt» hisoblanmasin
          last = null;
          state = { ...state, stopId: null, since: 0 };
          return stopWatch();
        }
        if (watch) return void evaluate();
        const sub = await Location.watchPositionAsync(
          { accuracy: Location.Accuracy.Balanced, distanceInterval: 0, timeInterval: 30_000 },
          (p) => {
            last = p;
            void evaluate();
          },
        );
        if (alive && !watch) watch = sub;
        else sub.remove();
      } catch {
        stopWatch();
      }
    };

    void check();
    const timer = setInterval(() => void check(), RECHECK_MS);
    const app = AppState.addEventListener("change", () => void check());
    return () => {
      alive = false;
      clearInterval(timer);
      app.remove();
      stopWatch();
    };
  }, [enabled, t]);
}
