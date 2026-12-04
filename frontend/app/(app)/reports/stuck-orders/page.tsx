import { TopBar } from "@/components/shell/topbar";
import { StuckOrdersPage } from "@/features/reports/stuck-orders";

export default function Page() {
  return (
    <>
      <TopBar titleKey="reportsStuckOrders" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <StuckOrdersPage />
      </main>
    </>
  );
}
