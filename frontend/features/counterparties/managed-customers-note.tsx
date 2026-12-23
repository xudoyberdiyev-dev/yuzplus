"use client";

import { useQuery } from "@tanstack/react-query";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { Alert } from "@/components/ui/alert";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, unwrap } from "@/lib/api/client";
import { formatQuantity } from "@/lib/format";

/**
 * V2-M2: xodim nofaol qilinayotganda — u masʼul boʻlgan mijozlar soni va ularni boshqa xodimga oʻtkazish eslatmasi.
 * Bloklashni toʻxtatmaydi; «Yangi imkoniyatlar» oʻchiq yoki mijozlarni koʻrish ruxsati yoʻq boʻlsa — koʻrinmaydi.
 */
export function ManagedCustomersNote({ employeeId }: { employeeId: number }) {
  const t = useTranslations("counterparties.manager");
  const me = useMe();
  const on = useFeature("new_features") && can(me.data, "clients.view");
  const q = useQuery({
    queryKey: ["counterparties", "list", "managed", employeeId],
    queryFn: () =>
      unwrap(
        api.GET("/api/counterparties", {
          params: { query: { role: "CUSTOMER", status: "ALL", managerId: employeeId, size: 1 } },
        }),
      ),
    enabled: on,
  });
  const total = q.data?.total ?? 0;
  if (!on || total === 0) return null;
  return (
    <Alert tone="warning" title={t("leaveT", { count: formatQuantity(total) })}>
      {t("leaveText")}{" "}
      <Link href={`/customers?managerId=${employeeId}`} className="text-link hover:underline">
        {t("leaveLink")}
      </Link>
    </Alert>
  );
}
