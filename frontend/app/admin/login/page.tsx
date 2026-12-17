import type { Metadata } from "next";
import { PlatformLoginScreen } from "./screen";

export const metadata: Metadata = { title: "Platformaga kirish — 100+", robots: { index: false, follow: false } };

export default function PlatformLoginPage() {
  return <PlatformLoginScreen />;
}
