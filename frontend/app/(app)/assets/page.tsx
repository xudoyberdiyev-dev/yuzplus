import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { AssetsPage } from "@/features/assets/assets-page";

export default function Page() {
  return (
    <>
      <TopBar titleKey="assets" />
      <main className="flex-1 overflow-y-auto p-6">
        <Suspense>
          <AssetsPage />
        </Suspense>
      </main>
    </>
  );
}
