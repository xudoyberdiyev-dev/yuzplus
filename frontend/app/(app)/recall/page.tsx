import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { RecallPage } from "@/features/recall/recall-page";

export default function Page() {
  return (
    <>
      <TopBar titleKey="recall" />
      <main className="flex-1 overflow-y-auto p-6">
        <Suspense>
          <RecallPage />
        </Suspense>
      </main>
    </>
  );
}
