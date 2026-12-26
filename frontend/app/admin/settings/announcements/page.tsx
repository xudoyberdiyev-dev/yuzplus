import type { Metadata } from "next";
import { AnnouncementsScreen } from "./announcements-screen";

export const metadata: Metadata = { title: "Eʼlonlar — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformAnnouncementsPage() {
  return <AnnouncementsScreen />;
}
