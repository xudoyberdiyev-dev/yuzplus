import type { Metadata } from "next";
import { TemplatesScreen } from "./templates-screen";

export const metadata: Metadata = { title: "Shablonlar — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformTemplatesPage() {
  return <TemplatesScreen />;
}
