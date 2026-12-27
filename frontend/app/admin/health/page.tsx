import type { Metadata } from "next";
import { HealthScreen } from "./health-screen";

export const metadata: Metadata = { title: "Platforma holati — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformHealthPage() {
  return <HealthScreen />;
}
