import type { Metadata } from "next";
import { SupportScreen } from "./support-screen";

export const metadata: Metadata = { title: "Qoʻllab-quvvatlash — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformSupportPage() {
  return <SupportScreen />;
}
