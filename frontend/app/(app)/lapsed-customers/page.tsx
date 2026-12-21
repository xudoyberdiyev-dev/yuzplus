import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { LapsedPage } from "@/features/lapsed/lapsed-page";

export default function Page() {
  return (
    <>
      <TopBar titleKey="lapsed" />
      <main className="flex-1 overflow-y-auto p-6">
        <Suspense>
          <LapsedPage />
        </Suspense>
      </main>
    </>
  );
}
