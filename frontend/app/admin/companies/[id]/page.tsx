import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { CompanyCardScreen } from "./company-card-screen";

export const metadata: Metadata = { title: "Kompaniya — 100+ Platforma", robots: { index: false, follow: false } };

export default async function PlatformCompanyPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const n = Number(id);
  if (!Number.isInteger(n) || n <= 0) notFound();
  return <CompanyCardScreen key={n} id={n} />;
}
