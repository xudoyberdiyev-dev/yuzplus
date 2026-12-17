import type { Metadata } from "next";
import { CompaniesScreen } from "./companies-screen";

export const metadata: Metadata = { title: "Kompaniyalar — 100+ Platforma", robots: { index: false, follow: false } };

export default function PlatformHomePage() {
  return <CompaniesScreen />;
}
