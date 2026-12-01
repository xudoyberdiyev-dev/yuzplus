import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { BoxLabelsPage } from "@/features/orders/box-labels-page";

/** Ombor → «Quti etiketkalari» (ET, egasi 01.12.2026). */
export default function Page() {
  return (
    <>
      <TopBar titleKey="boxLabels" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <Suspense>
          <BoxLabelsPage />
        </Suspense>
      </main>
    </>
  );
}
