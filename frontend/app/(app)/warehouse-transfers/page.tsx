import { redirect } from "next/navigation";
import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { WarehouseTransfersPage } from "@/features/warehouse-transfers/warehouse-transfers-page";

/** K1 (V5-2): roʻyxat — yagona «Koʻchirish» sahifasida (turi tanlangan); ?new=1 / ?open=<id> — eski havolalar uchun qoladi. */
export default async function Page({ searchParams }: { searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const sp = await searchParams;
  if (sp.new === undefined && sp.open === undefined) redirect("/transfers?kind=OK");
  return (
    <>
      <TopBar titleKey="warehouseTransfers" />
      <main className="flex-1 overflow-y-auto p-6">
        <Suspense>
          <WarehouseTransfersPage />
        </Suspense>
      </main>
    </>
  );
}
