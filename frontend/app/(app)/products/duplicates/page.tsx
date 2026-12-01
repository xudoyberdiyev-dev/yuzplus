import { TopBar } from "@/components/shell/topbar";
import { DuplicatesPage } from "@/features/products/duplicates-page";

/** DP1.4: ehtimoliy dublikat mahsulotlar (Direktor/Admin). */
export default function Page() {
  return (
    <>
      <TopBar titleKey="products" />
      <main className="flex-1 overflow-y-auto p-6">
        <DuplicatesPage />
      </main>
    </>
  );
}
