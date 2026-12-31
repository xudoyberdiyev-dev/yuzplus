import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { MoneyAlertsPage } from "@/features/money-alerts/money-alerts-page";

/** Pul → «Pul nazorati» (AI2-2): qarz va pul ogohlantirishlari — faqat koʻrsatadi. */
export default function Page() {
  return (
    <>
      <TopBar titleKey="moneyAlerts" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <Suspense>
          <MoneyAlertsPage />
        </Suspense>
      </main>
    </>
  );
}
