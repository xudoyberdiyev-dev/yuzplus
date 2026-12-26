import type { Metadata } from "next";
import { TvScreen } from "@/features/tv/tv-screen";

export const metadata: Metadata = { title: "Ekran — 100+" };

/** TVM-2: televizor ekrani (ombor yoki rahbar) — sessiyasiz, «ekran kaliti» havolaning # qismida: /tv#k=… */
export default function TvPage() {
  return <TvScreen />;
}
