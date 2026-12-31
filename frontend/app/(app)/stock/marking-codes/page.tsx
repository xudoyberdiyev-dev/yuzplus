import { TopBar } from "@/components/shell/topbar";
import { MarkCodeStockPage } from "@/features/stock/mark-code-stock";

export default function Page() {
  return (
    <>
      <TopBar titleKey="markCodeStock" />
      <main className="flex-1 overflow-y-auto p-6">
        <MarkCodeStockPage />
      </main>
    </>
  );
}
