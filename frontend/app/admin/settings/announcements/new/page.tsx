import type { Metadata } from "next";
import { AnnouncementFormScreen } from "./announcement-form-screen";

export const metadata: Metadata = { title: "Yangi eʼlon — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformNewAnnouncementPage() {
  return <AnnouncementFormScreen />;
}
