import { TopBar } from "@/components/shell/topbar";
import { AvgSalesPage } from "@/features/avg-sales/avg-sales-page";

export default function Page() {
  return (
    <>
      <TopBar titleKey="avgSales" />
      <main className="flex-1 overflow-y-auto p-4 sm:p-6">
        <AvgSalesPage />
      </main>
    </>
  );
}
