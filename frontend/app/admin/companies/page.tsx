import type { Metadata } from "next";
import { CompaniesScreen } from "./companies-screen";

export const metadata: Metadata = { title: "Kompaniyalar — 100+ Platforma", robots: { index: false, follow: false } };

/** SA-KARKAS: kompaniyalar roʻyxati (oldin `/admin` da edi); `?q=` — ustki qatordagi qidiruvdan. */
export default async function PlatformCompaniesPage({
  searchParams,
}: {
  searchParams: Promise<Record<string, string | string[] | undefined>>;
}) {
  const sp = await searchParams;
  const q = typeof sp.q === "string" ? sp.q.slice(0, 100) : "";
  return <CompaniesScreen key={q} initialQuery={q} />;
}
