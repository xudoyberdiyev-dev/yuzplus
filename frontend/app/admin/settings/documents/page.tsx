import type { Metadata } from "next";
import { DocumentsScreen } from "./documents-screen";

export const metadata: Metadata = { title: "Hujjatlar versiyalari — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformDocumentsPage() {
  return <DocumentsScreen />;
}
