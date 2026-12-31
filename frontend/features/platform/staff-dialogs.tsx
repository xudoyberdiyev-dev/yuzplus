"use client";

import { Check, Minus, MonitorSmartphone } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Drawer } from "@/components/ui/drawer";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ApiError } from "@/lib/api/client";
import { formatDateTime, formatQuantity } from "@/lib/format";
import {
  PLATFORM_ROLES,
  ROLE_MATRIX,
  absoluteLink,
  auditActionKey,
  useEndSessions,
  useInviteStaff,
  useStaffAudit,
  useStaffBlock,
  useStaffPasswordReset,
  useStaffRole,
  useStaffSessions,
  useStaffTotpReset,
  type PlatformRole,
  type StaffRow,
} from "./api";
import { Secret } from "./secret";

export type StaffAction = "role" | "block" | "unblock" | "totp" | "reset";
type Link = { path: string; expiresAt: string };

const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;

function message(e: unknown, fallback: string): string {
  return e instanceof ApiError ? e.message : fallback;
}

/** «Xodim taklif qilish»: e-pochta, ism, telefon, rol → havola (48 soat). */
export function InviteModal({ open, onClose, onCreated }: { open: boolean; onClose: () => void; onCreated: (r: Link) => void }) {
  const t = useTranslations("platform");
  const invite = useInviteStaff();
  const [form, setForm] = useState({ email: "", fullName: "", phone: "", role: "SUPPORT" as PlatformRole });
  const [errors, setErrors] = useState<{ email?: string; fullName?: string }>({});
  const [serverError, setServerError] = useState<string | null>(null);

  function close() {
    setForm({ email: "", fullName: "", phone: "", role: "SUPPORT" });
    setErrors({});
    setServerError(null);
    onClose();
  }

  function submit() {
    const next: typeof errors = {};
    if (!EMAIL.test(form.email.trim())) next.email = t("emailInvalid");
    if (!form.fullName.trim()) next.fullName = t("fullNameRequired");
    setErrors(next);
    if (Object.keys(next).length > 0) return;
    setServerError(null);
    invite.mutate(
      { email: form.email.trim(), fullName: form.fullName.trim(), phone: form.phone.trim() || undefined, role: form.role },
      {
        onSuccess: (r) => {
          setForm({ email: "", fullName: "", phone: "", role: "SUPPORT" });
          onCreated(r);
        },
        onError: (e) => setServerError(message(e, t("emailInvalid"))),
      },
    );
  }

  return (
    <Modal
      open={open}
      onClose={close}
      title={t("inviteTitle")}
      size="md"
      primaryAction={{ label: t("sendInvite"), onClick: submit, loading: invite.isPending }}
      secondaryAction={{ label: t("back"), onClick: close }}
    >
      <div className="flex flex-col gap-[16px]">
        <p className="text-body text-text-secondary">{t("inviteText")}</p>
        {serverError ? <Alert tone="danger" title={serverError} /> : null}
        <TextField
          label={t("email")}
          value={form.email}
          onChange={(v) => setForm((f) => ({ ...f, email: v }))}
          placeholder={t("emailPh")}
          error={errors.email}
          inputMode="email"
          required
          slashFocus={false}
          autoFocus
        />
        <TextField
          label={t("fullName")}
          value={form.fullName}
          onChange={(v) => setForm((f) => ({ ...f, fullName: v }))}
          placeholder={t("fullNamePh")}
          error={errors.fullName}
          required
          slashFocus={false}
        />
        <TextField
          label={t("phone")}
          value={form.phone}
          onChange={(v) => setForm((f) => ({ ...f, phone: v }))}
          placeholder={t("phonePh")}
          inputMode="tel"
          slashFocus={false}
        />
        <Select
          label={t("colRole")}
          value={form.role}
          onChange={(v) => v && setForm((f) => ({ ...f, role: v as PlatformRole }))}
          options={PLATFORM_ROLES.map((r) => ({ value: r, label: t(`role_${r}`) }))}
        />
      </div>
    </Modal>
  );
}

/** Rol / bloklash / qayta yoqish / 2FA / parol tiklash — hammasi sabab bilan. */
export function StaffActionModal({
  action,
  onClose,
  onLink,
}: {
  action: { kind: StaffAction; row: StaffRow } | null;
  onClose: () => void;
  onLink: (r: Link, title: string) => void;
}) {
  const t = useTranslations("platform");
  const role = useStaffRole();
  const block = useStaffBlock();
  const totp = useStaffTotpReset();
  const reset = useStaffPasswordReset();
  const [reason, setReason] = useState("");
  const [newRole, setNewRole] = useState<PlatformRole | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);

  if (!action) return null;
  const { kind, row } = action;
  const name = row.fullName ?? row.login;
  const chosenRole = newRole ?? row.role;

  function close() {
    setReason("");
    setNewRole(null);
    setError(null);
    setServerError(null);
    onClose();
  }

  const handlers = {
    onError: (e: unknown) => setServerError(message(e, t("reasonRequired"))),
  };

  function submit() {
    if (!reason.trim()) {
      setError(t("reasonRequired"));
      return;
    }
    setError(null);
    setServerError(null);
    const r = reason.trim();
    const done = (title: string) => () => {
      toast({ tone: "success", title });
      close();
    };
    if (kind === "role")
      role.mutate({ id: row.accountId, role: chosenRole, reason: r }, { ...handlers, onSuccess: done(t("roleChanged")) });
    else if (kind === "block") block.mutate({ id: row.accountId, reason: r, block: true }, { ...handlers, onSuccess: done(t("blocked")) });
    else if (kind === "unblock")
      block.mutate({ id: row.accountId, reason: r, block: false }, { ...handlers, onSuccess: done(t("unblocked")) });
    else if (kind === "totp") totp.mutate({ id: row.accountId, reason: r }, { ...handlers, onSuccess: done(t("totpReset")) });
    else
      reset.mutate(
        { id: row.accountId, reason: r },
        {
          ...handlers,
          onSuccess: (link) => {
            const title = t("resetTitle", { name });
            close();
            onLink(link, title);
          },
        },
      );
  }

  const meta: Record<StaffAction, { title: string; text: string; button: string; danger: boolean }> = {
    role: { title: t("roleTitle", { name }), text: t("roleText"), button: t("save"), danger: false },
    block: { title: t("blockTitle", { name }), text: t("blockText"), button: t("actBlock"), danger: true },
    unblock: { title: t("unblockTitle", { name }), text: t("unblockText"), button: t("actUnblock"), danger: false },
    totp: { title: t("totpTitle", { name }), text: t("totpText"), button: t("actTotpReset"), danger: true },
    reset: { title: t("resetTitle", { name }), text: t("resetText"), button: t("createLink"), danger: false },
  };
  const m = meta[kind];
  const pending = role.isPending || block.isPending || totp.isPending || reset.isPending;

  return (
    <Modal
      open
      onClose={close}
      title={m.title}
      tone={m.danger ? "danger" : "default"}
      size="md"
      primaryAction={{ label: m.button, onClick: submit, loading: pending, disabled: kind === "role" && chosenRole === row.role }}
      secondaryAction={{ label: t("back"), onClick: close }}
    >
      <div className="flex flex-col gap-[16px]">
        <p className="text-body text-text-secondary">{m.text}</p>
        {serverError ? <Alert tone="danger" title={serverError} /> : null}
        {kind === "role" ? (
          <Select
            label={t("newRole")}
            value={chosenRole}
            onChange={(v) => v && setNewRole(v as PlatformRole)}
            options={PLATFORM_ROLES.map((r) => ({ value: r, label: t(`role_${r}`) }))}
          />
        ) : null}
        <TextField
          label={t("reason")}
          value={reason}
          onChange={setReason}
          placeholder={t("reasonPh")}
          error={error ?? undefined}
          required
          slashFocus={false}
          autoFocus
        />
      </div>
    </Modal>
  );
}

/** Bir marta koʻrsatiladigan havola (taklif yoki parol tiklash). */
export function LinkModal({ link, onClose }: { link: (Link & { title: string }) | null; onClose: () => void }) {
  const t = useTranslations("platform");
  if (!link) return null;
  const url = absoluteLink(link.path, typeof window === "undefined" ? "" : window.location.origin);
  return (
    <Modal open onClose={onClose} title={link.title} size="md" primaryAction={{ label: t("done"), onClick: onClose }} hideSecondary>
      <div className="flex flex-col gap-[16px]">
        <Alert tone="warning" title={t("linkOnce")} />
        <Secret label={t("linkReady")} value={url} copyLabel={t("copy")} copiedLabel={t("copied")} />
        <p className="text-caption text-text-secondary">{t("linkUntil", { date: formatDateTime(new Date(link.expiresAt)) })}</p>
      </div>
    </Modal>
  );
}

/** Xodim paneli: faol seanslar (tugatish) va oxirgi 5 harakat. */
export function SessionsDrawer({ row, onClose }: { row: StaffRow | null; onClose: () => void }) {
  const t = useTranslations("platform");
  const id = row?.accountId ?? 0;
  const sessions = useStaffSessions(id, row !== null);
  const audit = useStaffAudit(id, row !== null);
  const end = useEndSessions();
  if (!row) return null;
  const name = row.fullName ?? row.login;
  const list = sessions.data ?? [];
  const others = list.filter((s) => !s.current);

  function endOne(sessionId?: number) {
    end.mutate(
      { id, sessionId },
      {
        onSuccess: () => toast({ tone: "success", title: t("sessionEnded") }),
        onError: (e) => toast({ tone: "danger", title: message(e, t("actionFailed")) }),
      },
    );
  }

  return (
    <Drawer
      open
      onClose={onClose}
      title={t("sessionsTitle", { name })}
      subtitle={row.email ?? row.login}
      actions={
        <>
          <Button variant="secondary" onClick={onClose}>
            {t("close")}
          </Button>
          {others.length > 0 ? (
            <Button variant="danger" loading={end.isPending} onClick={() => endOne(undefined)}>
              {row.me ? t("endAllMine") : t("endAll")}
            </Button>
          ) : null}
        </>
      }
    >
      <div className="flex flex-col gap-[20px]">
        <section className="flex flex-col gap-[8px]">
          <h3 className="text-table font-semibold">{t("activeSessions", { count: formatQuantity(list.length) })}</h3>
          {sessions.isError ? (
            <ErrorState error={sessions.error} onRetry={() => void sessions.refetch()} />
          ) : !sessions.data ? (
            <Skeleton className="h-[52px] w-full" />
          ) : list.length === 0 ? (
            <p className="text-body text-text-secondary">{t("noSessions")}</p>
          ) : (
            list.map((s) => (
              <div key={s.id} className="flex items-center gap-[8px] rounded-card border border-border px-[12px] py-[8px] text-table">
                <Icon icon={MonitorSmartphone} size={16} className="text-text-secondary" />
                <span className="flex min-w-0 flex-1 flex-col gap-[2px]">
                  <span className="truncate font-medium">{s.device ?? t("unknownDevice")}</span>
                  <span className="text-caption text-text-secondary">
                    <span className="font-mono">{s.ip ?? "—"}</span> · {t("lastSeen", { date: formatDateTime(new Date(s.lastSeenAt)) })}
                    {s.current ? ` · ${t("thisSession")}` : ""}
                  </span>
                </span>
                {s.current ? null : (
                  <Button variant="secondary" size="sm" onClick={() => endOne(s.id)} disabled={end.isPending}>
                    {t("endSession")}
                  </Button>
                )}
              </div>
            ))
          )}
        </section>
        <section className="flex flex-col gap-[8px]">
          <h3 className="text-table font-semibold">{t("recentActions")}</h3>
          {audit.isError ? (
            <ErrorState error={audit.error} onRetry={() => void audit.refetch()} />
          ) : !audit.data ? (
            <Skeleton className="h-[52px] w-full" />
          ) : audit.data.length === 0 ? (
            <p className="text-body text-text-secondary">{t("noActions")}</p>
          ) : (
            <ul className="flex flex-col gap-[6px]">
              {audit.data.map((a) => {
                const key = auditActionKey(a.action);
                return (
                  <li key={a.id} className="flex gap-[8px] text-table">
                    <span className="w-[136px] shrink-0 text-text-secondary tabular-nums">{formatDateTime(new Date(a.occurredAt))}</span>
                    <span className="min-w-0 flex-1">
                      {key ? t(key) : a.action}
                      {a.companyName ? <span className="text-text-secondary"> · {a.companyName}</span> : null}
                    </span>
                  </li>
                );
              })}
            </ul>
          )}
        </section>
      </div>
    </Drawer>
  );
}

/** «Rollar va ruxsatlar» — faqat koʻrish (matritsa kodda qatʼiy). */
export function RolesMatrix() {
  const t = useTranslations("platform");
  return (
    <div className="flex flex-col gap-[12px]">
      <Alert tone="info" title={t("permissionsTitle")}>
        {t("permissionsText")}
      </Alert>
      <div className="overflow-x-auto rounded-card border border-border bg-surface">
        <table className="w-full min-w-[760px] text-table">
          <thead className="bg-table-header text-left text-text-secondary">
            <tr>
              <th className="px-[16px] py-[10px] font-medium">{t("colPermission")}</th>
              {PLATFORM_ROLES.map((r) => (
                <th key={r} className="px-[16px] py-[10px] text-center font-medium">
                  {t(`role_${r}`)}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {ROLE_MATRIX.map((g) => (
              <MatrixGroup key={g.group} group={g} />
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

function MatrixGroup({ group }: { group: (typeof ROLE_MATRIX)[number] }) {
  const t = useTranslations("platform");
  return (
    <>
      <tr className="border-t border-border bg-table-header">
        <td colSpan={5} className="px-[16px] py-[8px] font-semibold">
          {t(`perm_group_${group.group}` as "perm_group_home")}
        </td>
      </tr>
      {group.rows.map((r) => (
        <tr key={r.key} className="border-t border-border">
          <td className="px-[16px] py-[8px]">{t(`perm_${r.key.replace(".", "_")}` as "perm_home_view")}</td>
          {PLATFORM_ROLES.map((role) =>
            r.roles.includes(role) ? (
              <td key={role} className="px-[16px] py-[8px] text-center text-success">
                <Icon icon={Check} size={16} className="mx-auto" role="img" aria-hidden={false} aria-label={t("allowed")} />
              </td>
            ) : (
              <td key={role} className="px-[16px] py-[8px] text-center text-text-secondary">
                <Icon icon={Minus} size={16} className="mx-auto" role="img" aria-hidden={false} aria-label={t("denied")} />
              </td>
            ),
          )}
        </tr>
      ))}
    </>
  );
}
