import { useEffect, useState } from "react";
import { Redirect } from "expo-router";
import { hasSession } from "../lib/auth";
import { hasPin } from "../lib/pin-store";
import { routeGuard, type GuardTarget } from "../lib/lock-core";
import { isUnlocked } from "../lib/lock";

/**
 * Boshlanish: darvoza (routeGuard) bilan bir xil qoida — seans yoʻq → login; PIN bor → PIN bilan kirish;
 * login endigina oʻtgan, PIN yoʻq → PIN oʻrnatish; allaqachon ochilgan boʻlsa → /home.
 */
export default function Start() {
  const [target, setTarget] = useState<GuardTarget | "/home" | null>(null);
  useEffect(() => {
    void Promise.all([hasSession(), hasPin()]).then(([s, p]) => setTarget(routeGuard("/home", s, p, isUnlocked()) ?? "/home"));
  }, []);
  return target ? <Redirect href={target} /> : null;
}
