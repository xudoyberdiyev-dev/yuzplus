import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { OnlinePaymentsPage } from "@/features/cash/online-payments-page";

/** Pul → Kassa → «Tasdiqlanmagan online toʻlovlar» (HD5). */
export default function Page() {
  return (
    <>
      <TopBar titleKey="onlinePayments" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <Suspense>
          <OnlinePaymentsPage />
        </Suspense>
      </main>
    </>
  );
}
