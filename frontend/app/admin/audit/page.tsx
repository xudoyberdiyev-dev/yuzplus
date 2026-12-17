import type { Metadata } from "next";
import { AuditScreen } from "./audit-screen";

export const metadata: Metadata = { title: "Audit — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformAuditPage() {
  return <AuditScreen />;
}
