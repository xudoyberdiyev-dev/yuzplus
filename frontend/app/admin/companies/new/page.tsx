import type { Metadata } from "next";
import { NewCompanyWizard } from "@/features/platform/new-company-wizard";

export const metadata: Metadata = { title: "Yangi kompaniya — 100+ Platforma", robots: { index: false, follow: false } };

export default function NewCompanyPage() {
  return <NewCompanyWizard />;
}
