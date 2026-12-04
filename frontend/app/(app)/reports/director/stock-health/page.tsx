import { TopBar } from "@/components/shell/topbar";
import { StockHealthPage } from "@/features/reports/director/stock-health";

export default function Page() {
  return (
    <>
      <TopBar titleKey="reportsStockHealth" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <StockHealthPage />
      </main>
    </>
  );
}
