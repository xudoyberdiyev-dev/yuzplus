import { TopBar } from "@/components/shell/topbar";
import { CashFlowPage } from "@/features/reports/director/cash-flow";

export default function Page() {
  return (
    <>
      <TopBar titleKey="reportsCashFlow" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <CashFlowPage />
      </main>
    </>
  );
}
