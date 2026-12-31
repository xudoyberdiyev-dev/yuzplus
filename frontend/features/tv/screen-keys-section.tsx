"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleCheck, CircleMinus, Copy, Monitor, Plus } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Consequences, Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can, canAny } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useBranches } from "@/features/employees/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime } from "@/lib/format";
import { screenLink } from "./tv-math";

type Row = components["schemas"]["ScreenKeyRow"];
type Kind = "WAREHOUSE" | "MANAGER";

const KEY = ["settings", "screen-keys"];
const ALL = "ALL";

/**
 * TVM-2: Sozlamalar → Xavfsizlik → «Televizor ekranlari» (settings.security, «Yangi imkoniyatlar» yoqilgan).
 * Kalit yaratilganda havola faqat bir marta koʻrsatiladi; bekor qilingan kalit darhol ishlamaydi.
 */
export function ScreenKeysSection() {
  const t = useTranslations("tv.admin");
  const qc = useQueryClient();
  const q = useQuery({ queryKey: KEY, queryFn: () => unwrap(api.GET("/api/screen-keys")) });
  const branches = useBranches();
  const me = useMe();
  // Server bilan bir qoida: butun kompaniya — faqat barcha filiallarni koʻradiganga; rahbar ekrani — pul va qarz koʻrish ruxsati bilan
  const allBranches = me.data?.allBranches ?? false;
  const ownBranch = me.data?.branchId ?? null;
  const canManager = canAny(me.data, ["reports.all", "reports.view"]) && can(me.data, "cdebt.view");
  const defaultBranch = allBranches || ownBranch === null ? ALL : String(ownBranch);
  const [form, setForm] = useState<{ name: string; kind: Kind; branch: string } | null>(null);
  const [issued, setIssued] = useState<string | null>(null);
  const [revoking, setRevoking] = useState<Row | null>(null);

  const create = useMutation({
    mutationFn: async (f: { name: string; kind: Kind; branch: string }) => {
      await ensureCsrf();
      return unwrap(
        api.POST("/api/screen-keys", {
          body: { name: f.name.trim(), kind: f.kind, branchId: f.branch === ALL ? undefined : Number(f.branch) },
        }),
      );
    },
    onSuccess: (r) => {
      void qc.invalidateQueries({ queryKey: KEY });
      setForm(null);
      setIssued(screenLink(window.location.origin, r.token));
    },
    onError: (e) => toast({ tone: "danger", title: t("createFailed"), description: describeError(e).message ?? undefined }),
  });

  const revoke = useMutation({
    mutationFn: async (id: number) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/screen-keys/{id}/revoke", { params: { path: { id } } }));
    },
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: KEY });
      setRevoking(null);
      toast({ tone: "success", title: t("revoked") });
    },
    onError: (e) => toast({ tone: "danger", title: t("revokeFailed"), description: describeError(e).message ?? undefined }),
  });

  const branchOptions = [
    ...(allBranches ? [{ value: ALL, label: t("company") }] : []),
    ...(branches.data ?? []).filter((b) => allBranches || b.id === ownBranch).map((b) => ({ value: String(b.id), label: b.name })),
  ];
  const kindOptions = [
    { value: "WAREHOUSE", label: t("kindWarehouse"), sub: t("kindWarehouseHint") },
    ...(canManager ? [{ value: "MANAGER", label: t("kindManager"), sub: t("kindManagerHint") }] : []),
  ];

  return (
    <div className="flex flex-col gap-3 border-t border-border px-6 py-4">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h3 className="flex items-center gap-2 text-[15px] font-semibold">
            <Monitor size={16} strokeWidth={1.5} aria-hidden />
            {t("title")}
          </h3>
          <p className="mt-1 text-[13px] leading-[18px] text-text-secondary">{t("sub")}</p>
        </div>
        <Button variant="secondary" icon={Plus} onClick={() => setForm({ name: "", kind: "WAREHOUSE", branch: defaultBranch })}>
          {t("create")}
        </Button>
      </div>
      {q.error ? (
        <ErrorState description={t("loadFailed")} onRetry={() => q.refetch()} />
      ) : !q.data ? (
        <Skeleton className="h-20 w-full" />
      ) : q.data.length === 0 ? (
        <EmptyState icon={Monitor} title={t("emptyTitle")} description={t("emptyText")} />
      ) : (
        <table className="w-full text-[13px]">
          <thead className="bg-table-header text-left text-text-secondary">
            <tr>
              <th className="px-3 py-2 font-medium">{t("name")}</th>
              <th className="px-3 py-2 font-medium">{t("kind")}</th>
              <th className="px-3 py-2 font-medium">{t("branch")}</th>
              <th className="px-3 py-2 font-medium">{t("lastUsed")}</th>
              <th className="px-3 py-2 font-medium">{t("status")}</th>
              <th className="px-3 py-2" />
            </tr>
          </thead>
          <tbody>
            {q.data.map((r) => (
              <tr key={r.id} className="border-t border-border">
                <td className="px-3 py-2">
                  <div className="font-medium">{r.name}</div>
                  <div className="text-[12px] text-text-secondary">
                    {t("createdBy", { name: r.createdBy, at: formatDateTime(new Date(r.createdAt)) })}
                  </div>
                </td>
                <td className="px-3 py-2">{r.kind === "MANAGER" ? t("kindManager") : t("kindWarehouse")}</td>
                <td className="px-3 py-2">{r.branchName ?? t("company")}</td>
                <td className="px-3 py-2">{r.lastUsedAt ? formatDateTime(new Date(r.lastUsedAt)) : "—"}</td>
                <td className="px-3 py-2">
                  {r.revokedAt ? (
                    <Badge tone="neutral" icon={CircleMinus}>
                      {t("statusRevoked")}
                    </Badge>
                  ) : (
                    <Badge tone="success" icon={CircleCheck}>
                      {t("statusActive")}
                    </Badge>
                  )}
                </td>
                <td className="px-3 py-2 text-right">
                  {r.revokedAt ? null : (
                    <Button variant="tertiary" size="sm" onClick={() => setRevoking(r)}>
                      {t("revoke")}
                    </Button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <Modal
        open={form !== null}
        onClose={() => setForm(null)}
        title={t("createTitle")}
        primaryAction={{
          label: t("createAction"),
          loading: create.isPending,
          disabled: !form?.name.trim(),
          onClick: () => form && create.mutate(form),
        }}
        secondaryAction={{ label: t("cancel"), onClick: () => setForm(null) }}
      >
        {form ? (
          <div className="flex flex-col gap-4">
            <TextField label={t("name")} value={form.name} onChange={(v) => setForm({ ...form, name: v })} maxLength={100} required />
            <Select
              label={t("kind")}
              value={form.kind}
              onChange={(v) => setForm({ ...form, kind: v === "MANAGER" && canManager ? "MANAGER" : "WAREHOUSE" })}
              options={kindOptions}
            />
            <Select
              label={t("branch")}
              value={form.branch}
              onChange={(v) => setForm({ ...form, branch: v ?? defaultBranch })}
              options={branchOptions}
              loading={branches.isPending}
            />
          </div>
        ) : null}
      </Modal>

      <Modal
        open={issued !== null}
        onClose={() => setIssued(null)}
        title={t("issuedTitle")}
        primaryAction={{
          label: t("copy"),
          onClick: () => {
            if (issued) void navigator.clipboard?.writeText(issued).then(() => toast({ tone: "success", title: t("copied") }));
          },
        }}
        secondaryAction={{ label: t("close"), onClick: () => setIssued(null) }}
      >
        <p className="text-body text-text-secondary">{t("issuedText")}</p>
        <p className="mt-3 flex items-center gap-2 rounded-md border border-border bg-background p-3 font-mono text-[12px] break-all">
          <Copy size={14} strokeWidth={1.5} aria-hidden className="shrink-0 text-text-secondary" />
          {issued}
        </p>
      </Modal>

      <Modal
        open={revoking !== null}
        onClose={() => setRevoking(null)}
        tone="danger"
        title={t("revokeTitle")}
        primaryAction={{ label: t("revokeAction"), loading: revoke.isPending, onClick: () => revoking && revoke.mutate(revoking.id) }}
        secondaryAction={{ label: t("cancel"), onClick: () => setRevoking(null) }}
      >
        <p className="text-body text-text-secondary">{t("revokeText", { name: revoking?.name ?? "" })}</p>
        <Consequences items={[t("revokeAudit")]} />
      </Modal>
    </div>
  );
}
