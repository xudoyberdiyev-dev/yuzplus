import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { NewZoneTransferFromUrl } from "@/features/zone-transfers/zk-new-page";
import { FreshOnPush } from "@/components/shell/fresh-on-push";

/** ZK — yangi zona koʻchirishi (prototip `TransferDoc`). */
export default function Page() {
  return (
    <>
      <TopBar titleKey="transfers" />
      <main className="flex-1 overflow-y-auto p-6">
        <FreshOnPush>
          <Suspense>
            <NewZoneTransferFromUrl />
          </Suspense>
        </FreshOnPush>
      </main>
    </>
  );
}
