import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { CustodyPage } from "@/features/custody/custody-page";

/** Pul → «Javobgarlik» (V2-M4-5): kim qoʻlida qancha pul va qaytgan tovar, taqsimlanmagan pullar. */
export default function Page() {
  return (
    <>
      <TopBar titleKey="custody" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <Suspense>
          <CustodyPage />
        </Suspense>
      </main>
    </>
  );
}
