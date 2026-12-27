import type { Metadata } from "next";
import { TariffsScreen } from "./tariffs-screen";

export const metadata: Metadata = { title: "Tariflar va modullar — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformTariffsPage() {
  return <TariffsScreen />;
}
