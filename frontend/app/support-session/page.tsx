import type { Metadata } from "next";
import { AuthShell } from "@/features/auth/auth-shell";
import { SupportSessionRedeem } from "@/features/support-access/support-session-redeem";

export const metadata: Metadata = { title: "Yordam xizmati seansi — 100+", referrer: "no-referrer" };

/** SA5-2: bir martalik havola (`#t=…`) → «Kompaniya nomidan kirish» seansi (faqat koʻrish). */
export default function SupportSessionPage() {
  return (
    <AuthShell>
      <SupportSessionRedeem />
    </AuthShell>
  );
}
