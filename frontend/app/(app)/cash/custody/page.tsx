import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { CustodyPage } from "@/features/cash/custody-page";

/** Pul → Kassa → «Javobgarlik» (V2-M4-4/5). */
export default function Page() {
  return (
    <>
      <TopBar titleKey="custody" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <Suspense>
          <CustodyPage />
        </Suspense>
      </main>
    </>
  );
}
