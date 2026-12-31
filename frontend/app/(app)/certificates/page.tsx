import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { CertificatesPage } from "@/features/certificates/certificates-page";

export default function Page() {
  return (
    <>
      <TopBar titleKey="certificates" />
      <main className="flex-1 overflow-y-auto p-6">
        <Suspense>
          <CertificatesPage />
        </Suspense>
      </main>
    </>
  );
}
