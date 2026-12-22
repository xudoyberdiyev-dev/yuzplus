"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Pencil } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Modal } from "@/components/ui/modal";
import { ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { PhoneField } from "@/components/ui/numeric-fields";
import { formatPhone, phoneComplete } from "@/lib/numeric-format";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can, canAny } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { TariffLimitsCard } from "@/features/organization/tariff-limits";
import { formatDateTime, formatQuantity } from "@/lib/format";

/** Yordam telefoni: raqam, «+», boʻsh joy, qavs, chiziqcha (backend bilan bir xil). */

/** Prototip AdminOrg «Kompaniya»: guruh maʼlumotlari va tizim holati; nom — company.edit bilan tahrirlanadi (audit). */
export function CompanyPage() {
  const t = useTranslations("company");
  const me = useMe();
  const qc = useQueryClient();
  const allowed = canAny(me.data, ["company.view", "company.edit"]);
  const canEdit = can(me.data, "company.edit");
  const co = useQuery({ queryKey: ["company"], queryFn: () => unwrap(api.GET("/api/company")), enabled: allowed });
  const [editing, setEditing] = useState<string | null>(null);
  const [tried, setTried] = useState(false);
  const [support, setSupport] = useState<{ phone: string; hours: string } | null>(null);
  const saveSupport = useMutation({
    mutationFn: async (v: { phone: string; hours: string }) => {
      await ensureCsrf();
      return unwrap(
        api.PUT("/api/company/support", { body: { supportPhone: v.phone.trim() || undefined, supportHours: v.hours.trim() || undefined } }),
      );
    },
    onSuccess: async (d) => {
      qc.setQueryData(["company"], d);
      await qc.invalidateQueries({ queryKey: ["auth", "login-info"] });
      setSupport(null);
      toast({ tone: "success", title: t("saved") });
    },
    onError: (e) => toast({ tone: "danger", title: t("saveFailed"), description: describeError(e).message ?? undefined }),
  });
  const save = useMutation({
    mutationFn: async (name: string) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/company", { body: { name } }));
    },
    onSuccess: async (d) => {
      qc.setQueryData(["company"], d);
      await qc.invalidateQueries({ queryKey: ["nav-badges"] });
      setEditing(null);
      toast({ tone: "success", title: t("saved") });
    },
    onError: (e) => toast({ tone: "danger", title: t("saveFailed"), description: describeError(e).message ?? undefined }),
  });

  if (me.data && !allowed) return <ForbiddenState description={t("forbidden")} />;
  const d = co.data;
  const rows: [string, string][] = d
    ? [
        [t("name"), d.name],
        [t("branches"), formatQuantity(d.branches)],
        [t("warehouses"), formatQuantity(d.warehouses)],
        [t("staff"), formatQuantity(d.employees)],
        [t("launched"), d.launchedAt ? `${formatDateTime(new Date(d.launchedAt))}${d.launchedBy ? ` · ${d.launchedBy}` : ""}` : "—"],
      ]
    : [];
  const empty = editing !== null && editing.trim() === "";
  // V1T-1: oʻzgartirilmagan eski qiymat tekshirilmaydi
  const phoneBad = support !== null && support.phone !== (d?.supportPhone ?? "") && !phoneComplete(support.phone);

  return (
    <>
      <div className="mb-4 flex items-start justify-between gap-4">
        <div>
          <h1 className="text-page-title">{t("title")}</h1>
          <p className="text-body text-text-secondary">{t("subtitle")}</p>
        </div>
        {canEdit && d ? (
          <Button icon={Pencil} onClick={() => (setEditing(d.name), setTried(false))}>
            {t("edit")}
          </Button>
        ) : null}
      </div>
      <div className="max-w-[720px]">
        {co.error ? (
          <ErrorState onRetry={() => co.refetch()} />
        ) : (
          <Card title={t("card")}>
            {d ? (
              <dl className="grid grid-cols-[minmax(160px,220px)_1fr] gap-x-6 gap-y-3 text-body">
                {rows.map(([k, v]) => (
                  <div key={k} className="contents">
                    <dt className="text-text-secondary">{k}</dt>
                    <dd className="font-medium">{v}</dd>
                  </div>
                ))}
              </dl>
            ) : (
              <Skeleton className="h-40 w-full" />
            )}
          </Card>
        )}
        {d ? <TariffLimitsCard className="mt-4" /> : null}
        {d ? (
          <Card
            className="mt-4"
            title={t("supportCard")}
            actions={
              canEdit ? (
                <Button
                  variant="secondary"
                  size="sm"
                  icon={Pencil}
                  onClick={() => setSupport({ phone: d.supportPhone ?? "", hours: d.supportHours ?? "" })}
                >
                  {t("supportEdit")}
                </Button>
              ) : null
            }
          >
            <dl className="grid grid-cols-[minmax(160px,220px)_1fr] gap-x-6 gap-y-3 text-body">
              {(
                [
                  [t("supportPhone"), d.supportPhone ? formatPhone(d.supportPhone) : d.supportPhone],
                  [t("supportHours"), d.supportHours],
                ] as const
              ).map(([k, v]) => (
                <div key={k} className="contents">
                  <dt className="text-text-secondary">{k}</dt>
                  <dd className={v ? "font-medium" : "text-text-secondary"}>{v || t("notSet")}</dd>
                </div>
              ))}
            </dl>
            <p className="mt-3 text-caption text-text-secondary">{t("supportHint")}</p>
          </Card>
        ) : null}
      </div>
      <Modal
        open={support !== null}
        onClose={() => setSupport(null)}
        title={t("supportTitle")}
        primaryAction={{
          label: t("save"),
          loading: saveSupport.isPending,
          disabled: phoneBad,
          onClick: () => {
            if (support && !phoneBad) saveSupport.mutate(support);
          },
        }}
        secondaryAction={{ label: t("cancel"), onClick: () => setSupport(null) }}
      >
        <div className="flex flex-col gap-4">
          <PhoneField
            label={t("supportPhone")}
            value={support?.phone ?? ""}
            onChange={(v) => setSupport((s) => (s ? { ...s, phone: v } : s))}
            error={phoneBad ? t("phoneInvalid") : undefined}
          />
          <TextField
            label={t("supportHours")}
            value={support?.hours ?? ""}
            onChange={(v) => setSupport((s) => (s ? { ...s, hours: v } : s))}
            placeholder={t("supportHoursPh")}
            hint={t("supportHint")}
          />
        </div>
      </Modal>
      <Modal
        open={editing !== null}
        onClose={() => setEditing(null)}
        title={t("editTitle")}
        primaryAction={{
          label: t("save"),
          loading: save.isPending,
          onClick: () => {
            setTried(true);
            if (editing && editing.trim() !== "") save.mutate(editing.trim());
          },
        }}
        secondaryAction={{ label: t("cancel"), onClick: () => setEditing(null) }}
      >
        <TextField
          label={t("name")}
          value={editing ?? ""}
          onChange={setEditing}
          required
          error={tried && empty ? t("required") : undefined}
          hint={t("nameHint")}
        />
      </Modal>
    </>
  );
}
