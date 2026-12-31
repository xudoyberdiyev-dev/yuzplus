import type { Metadata } from "next";
import { redirect } from "next/navigation";
import { HomeScreen } from "./home-screen";

export const metadata: Metadata = { title: "Bosh sahifa — 100+ Platforma", robots: { index: false, follow: false } };

/**
 * SA-KARKAS: `/admin` — super admin «Bosh sahifa». Kompaniyalar roʻyxati `/admin/companies` ga koʻchdi:
 * eski parametrli havola (`/admin?q=…`) — roʻyxatga yoʻnaltiriladi.
 */
export default async function PlatformHomePage({ searchParams }: { searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const sp = await searchParams;
  const keys = Object.keys(sp);
  if (keys.length > 0) {
    const qs = new URLSearchParams();
    for (const k of keys) {
      const v = sp[k];
      for (const one of Array.isArray(v) ? v : v === undefined ? [] : [v]) qs.append(k, one);
    }
    redirect(`/admin/companies?${qs.toString()}`);
  }
  return <HomeScreen />;
}
