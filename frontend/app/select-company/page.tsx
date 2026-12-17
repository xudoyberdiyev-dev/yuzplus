import type { Metadata } from "next";
import { AuthShell } from "@/features/auth/auth-shell";
import { CompanySelect } from "@/features/auth/company-select";
import { PasswordExit } from "../password/password-form";

export const metadata: Metadata = { title: "Kompaniyani tanlang — 100+" };

/** SA0-3: «100+ ID» — kompaniya tanlash (2 va undan koʻp aʼzolik). */
export default async function SelectCompanyPage({ searchParams }: { searchParams: Promise<{ next?: string }> }) {
  const { next } = await searchParams;
  const safe = next && next.startsWith("/") && !next.startsWith("//") ? next : "/";
  return (
    <AuthShell topRight={<PasswordExit />}>
      <CompanySelect next={safe} />
    </AuthShell>
  );
}
