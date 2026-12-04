import { TopBar } from "@/components/shell/topbar";
import { ProfitLossPage } from "@/features/reports/director/profit-loss";

export default function Page() {
  return (
    <>
      <TopBar titleKey="reportsProfitLoss" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <ProfitLossPage />
      </main>
    </>
  );
}
