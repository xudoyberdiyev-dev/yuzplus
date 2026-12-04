import { TopBar } from "@/components/shell/topbar";
import { DebtCollectionPage } from "@/features/reports/director/debt-collection";

export default function Page() {
  return (
    <>
      <TopBar titleKey="reportsDebtCollection" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <DebtCollectionPage />
      </main>
    </>
  );
}
