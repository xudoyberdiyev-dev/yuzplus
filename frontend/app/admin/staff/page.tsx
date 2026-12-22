import type { Metadata } from "next";
import { StaffScreen } from "./staff-screen";

export const metadata: Metadata = { title: "Xodimlar — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformStaffPage() {
  return <StaffScreen />;
}
