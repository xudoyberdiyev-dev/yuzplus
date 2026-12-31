import type { Metadata } from "next";
import { MaintenanceScreen } from "./maintenance-screen";

export const metadata: Metadata = { title: "Texnik ishlar rejimi — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformMaintenancePage() {
  return <MaintenanceScreen />;
}
