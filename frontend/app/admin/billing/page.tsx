import type { Metadata } from "next";
import { BillingScreen } from "./billing-screen";

export const metadata: Metadata = { title: "Toʻlovlar — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformBillingPage() {
  return <BillingScreen />;
}
