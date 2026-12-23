import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { AccountingPage } from "@/features/accounting/accounting-page";

/** Pul → «Buxgalteriya» (V2-M3): oy boʻyicha kirim, sotuv, qaytarishlar va hisob-fakturalar yigʻmasi (faqat oʻqish). */
export default function Page() {
  return (
    <>
      <TopBar titleKey="accounting" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <Suspense>
          <AccountingPage />
        </Suspense>
      </main>
    </>
  );
}
