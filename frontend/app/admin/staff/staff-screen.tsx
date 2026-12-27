"use client";

import {
  Ban,
  Calculator,
  Crown,
  LifeBuoy,
  Store,
  CircleCheck,
  Clock,
  KeyRound,
  Lock,
  MonitorSmartphone,
  ShieldCheck,
  ShieldOff,
  UserCog,
  UserPlus,
  UsersRound,
  type LucideIcon,
} from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { RowMenu, type RowMenuItem } from "@/components/ui/row-menu";
import { Modal } from "@/components/ui/modal";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { Tabs } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import {
  hasPlatformPermission,
  initials,
  useResendInvite,
  useRevokeInvite,
  usePlatformMe,
  useStaff,
  type InviteRow,
  type PlatformRole,
  type StaffRow,
} from "@/features/platform/api";
import { PlatformPage } from "@/features/platform/platform-shell";
import { InviteModal, LinkModal, RolesMatrix, SessionsDrawer, StaffActionModal, type StaffAction } from "@/features/platform/staff-dialogs";
import { ApiError } from "@/lib/api/client";
import { formatDateTime } from "@/lib/format";

/**
 * Super admin: «Xodimlar va rollar» (design/superadmin «Xodimlar va rollar», SA1-4) — faqat Egasi (`staff.manage`).
 * Xodimlar va ochiq takliflar, rol/bloklash/2FA/parol tiklash (sabab majburiy), seanslar; «Rollar va ruxsatlar» — faqat koʻrish.
 */
export function StaffScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && (me.error.isUnauthorized || me.error.isForbidden);
  const allowed = hasPlatformPermission(me.data, "staff.manage");
  const staff = useStaff(me.isSuccess && allowed);
  const resend = useResendInvite();
  const revoke = useRevokeInvite();
  const [tab, setTab] = useState("staff");
  const [inviting, setInviting] = useState(false);
  const [action, setAction] = useState<{ kind: StaffAction; row: StaffRow } | null>(null);
  const [sessionsOf, setSessionsOf] = useState<StaffRow | null>(null);
  const [revoking, setRevoking] = useState<InviteRow | null>(null);
  const [link, setLink] = useState<{ path: string; expiresAt: string; title: string } | null>(null);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const errorText = (e: unknown) => (e instanceof ApiError ? e.message : t("actionFailed"));

  function staffMenu(row: StaffRow): RowMenuItem[] {
    const items: RowMenuItem[] = [
      { key: "sessions", label: t("actSessions"), icon: <Icon icon={MonitorSmartphone} size={16} />, onSelect: () => setSessionsOf(row) },
    ];
    if (row.me) return items;
    items.push({
      key: "role",
      label: t("actChangeRole"),
      icon: <Icon icon={UserCog} size={16} />,
      onSelect: () => setAction({ kind: "role", row }),
    });
    // Egasi (hozirgi yoki sobiq) hisobining 2FA va parolini boshqa xodim tiklay olmaydi — belgi serverdan (server ham rad etadi)
    if (row.status === "ACTIVE" && !row.resetLocked) {
      items.push(
        {
          key: "reset",
          label: t("actPasswordReset"),
          icon: <Icon icon={KeyRound} size={16} />,
          onSelect: () => setAction({ kind: "reset", row }),
        },
        {
          key: "totp",
          label: t("actTotpReset"),
          icon: <Icon icon={ShieldOff} size={16} />,
          onSelect: () => setAction({ kind: "totp", row }),
        },
      );
    }
    if (row.status === "ACTIVE") {
      items.push({
        key: "block",
        label: t("actBlock"),
        icon: <Icon icon={Ban} size={16} />,
        onSelect: () => setAction({ kind: "block", row }),
      });
    } else {
      items.push({
        key: "unblock",
        label: t("actUnblock"),
        icon: <Icon icon={CircleCheck} size={16} />,
        onSelect: () => setAction({ kind: "unblock", row }),
      });
    }
    return items;
  }

  function inviteMenu(row: InviteRow): RowMenuItem[] {
    return [
      {
        key: "resend",
        label: t("actResend"),
        onSelect: () =>
          resend.mutate(row.id, {
            onSuccess: (r) => {
              toast({ tone: "success", title: t("resent") });
              setLink({ path: r.path, expiresAt: r.expiresAt, title: t("inviteTitle") });
            },
            onError: (e) => toast({ tone: "danger", title: errorText(e) }),
          }),
      },
      { key: "revoke", label: t("actRevoke"), onSelect: () => setRevoking(row) },
    ];
  }

  const list = staff.data;
  const count = list ? list.staff.length + list.invites.length : undefined;

  return (
    <PlatformPage login={me.data?.login} active="staff">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <div className="flex flex-wrap items-end gap-[12px]">
          <div className="flex min-w-0 flex-1 flex-col gap-[4px]">
            <h1 className="text-page-title">{t("staffTitle")}</h1>
          </div>
          {allowed ? (
            <Button icon={UserPlus} onClick={() => setInviting(true)}>
              {t("inviteStaff")}
            </Button>
          ) : null}
        </div>

        {me.isSuccess && !allowed ? (
          <div className="rounded-card border border-border bg-surface">
            <EmptyState icon={Lock} title={t("noAccessTitle")} description={t("noAccessText")} />
          </div>
        ) : (
          <>
            <Tabs
              aria-label={t("staffTitle")}
              items={[
                { key: "staff", label: t("staffTab"), count },
                { key: "roles", label: t("rolesTab"), count: 4 },
              ]}
              value={tab}
              onChange={setTab}
            />
            {tab === "roles" ? (
              <RolesMatrix />
            ) : (
              <div className="relative overflow-x-auto rounded-card border border-border bg-surface">
                {me.isError && !unauthorized ? (
                  <ErrorState error={me.error} onRetry={() => void me.refetch()} />
                ) : staff.isError ? (
                  <ErrorState error={staff.error} onRetry={() => void staff.refetch()} />
                ) : !list ? (
                  <div className="flex flex-col gap-[8px] p-[16px]" aria-busy>
                    {[0, 1, 2, 3].map((i) => (
                      <Skeleton key={i} className="h-[52px] w-full" />
                    ))}
                  </div>
                ) : count === 0 ? (
                  <EmptyState icon={UsersRound} title={t("staffEmptyTitle")} description={t("staffEmptyText")} />
                ) : (
                  <table className="w-full min-w-[1120px] text-table">
                    <thead className="bg-table-header text-left text-text-secondary">
                      <tr>
                        <th className="px-[12px] py-[10px] font-medium">{t("colStaff")}</th>
                        <th className="px-[12px] py-[10px] font-medium">{t("colRole")}</th>
                        <th className="px-[12px] py-[10px] font-medium">{t("email")}</th>
                        <th className="px-[12px] py-[10px] font-medium">{t("phone")}</th>
                        <th className="px-[12px] py-[10px] font-medium">{t("col2fa")}</th>
                        <th className="px-[12px] py-[10px] font-medium">{t("colLastLogin")}</th>
                        <th className="px-[12px] py-[10px] font-medium">{t("colStatus")}</th>
                        <th className="px-[12px] py-[10px] text-right font-medium">
                          <span className="sr-only">{t("rowActions")}</span>
                        </th>
                      </tr>
                    </thead>
                    <tbody>
                      {list.staff.map((s) => (
                        <tr key={`s${s.accountId}`} className="border-t border-border">
                          <td className="max-w-[240px] px-[12px] py-[10px]">
                            <Person name={s.fullName ?? s.login} sub={s.me ? t("you") : s.login} />
                          </td>
                          <td className="px-[12px] py-[10px]">
                            <RoleBadge role={s.role} />
                          </td>
                          <ContactCells email={s.email} phone={s.phone} />
                          <td className="px-[12px] py-[10px]">
                            <div className="flex flex-col items-start gap-[2px]">
                              {s.totpEnabled ? (
                                <Badge tone="success" icon={ShieldCheck}>
                                  {t("totpOn")}
                                </Badge>
                              ) : (
                                <Badge tone="warning" icon={ShieldOff}>
                                  {t("totpOff")}
                                </Badge>
                              )}
                              {/* Tiklash amallari menyuda yoʻq — sababi qatorda (belgi serverdan) */}
                              {!s.me && s.status === "ACTIVE" && s.resetLocked ? (
                                <span className="text-caption text-text-secondary">{t("resetLockedNote")}</span>
                              ) : null}
                            </div>
                          </td>
                          <td className="px-[12px] py-[10px] whitespace-nowrap tabular-nums">
                            {s.lastLoginAt ? formatDateTime(new Date(s.lastLoginAt)) : t("never")}
                          </td>
                          <td className="px-[12px] py-[10px]">
                            {s.status === "BLOCKED" ? (
                              <div className="flex flex-col items-start gap-[2px]">
                                <Badge tone="danger" icon={Ban}>
                                  {t("staffBlocked")}
                                </Badge>
                                {s.blockedAt ? (
                                  <span className="text-caption text-text-secondary">
                                    {s.blockedReason
                                      ? t("blockedSince", { date: formatDateTime(new Date(s.blockedAt)), reason: s.blockedReason })
                                      : formatDateTime(new Date(s.blockedAt))}
                                  </span>
                                ) : null}
                              </div>
                            ) : (
                              <Badge tone="success" icon={CircleCheck}>
                                {t("staffActive")}
                              </Badge>
                            )}
                          </td>
                          <td className="px-[12px] py-[10px] text-right">
                            <RowMenu items={staffMenu(s)} label={t("rowActions")} />
                          </td>
                        </tr>
                      ))}
                      {list.invites.map((i) => (
                        <tr key={`i${i.id}`} className="border-t border-border">
                          <td className="max-w-[240px] px-[12px] py-[10px]">
                            <Person name={i.fullName} sub={i.email} />
                          </td>
                          <td className="px-[12px] py-[10px]">
                            <RoleBadge role={i.role} />
                          </td>
                          <ContactCells email={i.email} phone={i.phone} />
                          <td className="px-[12px] py-[10px] text-text-secondary">—</td>
                          <td className="px-[12px] py-[10px] text-text-secondary">—</td>
                          <td className="px-[12px] py-[10px]">
                            <div className="flex flex-col items-start gap-[2px]">
                              <Badge tone={i.expired ? "neutral" : "info"} icon={Clock}>
                                {i.expired ? t("staffExpired") : t("staffInvited")}
                              </Badge>
                              <span className="text-caption text-text-secondary">
                                {t("inviteUntil", { date: formatDateTime(new Date(i.expiresAt)) })}
                              </span>
                            </div>
                          </td>
                          <td className="px-[12px] py-[10px] text-right">
                            <RowMenu items={inviteMenu(i)} label={t("rowActions")} />
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </div>
            )}
          </>
        )}
      </div>

      <InviteModal
        open={inviting}
        onClose={() => setInviting(false)}
        onCreated={(r) => {
          setInviting(false);
          toast({ tone: "success", title: t("inviteSent") });
          setLink({ path: r.path, expiresAt: r.expiresAt, title: t("inviteTitle") });
        }}
      />
      <StaffActionModal
        action={action}
        onClose={() => setAction(null)}
        onLink={(r, title) => {
          setAction(null);
          setLink({ path: r.path, expiresAt: r.expiresAt, title });
        }}
      />
      <SessionsDrawer row={sessionsOf} onClose={() => setSessionsOf(null)} />
      <LinkModal link={link} onClose={() => setLink(null)} />
      <Modal
        open={revoking !== null}
        onClose={() => setRevoking(null)}
        title={revoking ? t("revokeTitle", { email: revoking.email }) : ""}
        tone="danger"
        size="sm"
        primaryAction={{
          label: t("actRevoke"),
          loading: revoke.isPending,
          onClick: () =>
            revoking &&
            revoke.mutate(revoking.id, {
              onSuccess: () => {
                toast({ tone: "success", title: t("revoked") });
                setRevoking(null);
              },
              onError: (e) => toast({ tone: "danger", title: errorText(e) }),
            }),
        }}
        secondaryAction={{ label: t("back"), onClick: () => setRevoking(null) }}
      >
        <p className="text-body text-text-secondary">{t("revokeText")}</p>
      </Modal>
    </PlatformPage>
  );
}

const ROLE_ICON: Record<PlatformRole, LucideIcon> = { OWNER: Crown, SUPPORT: LifeBuoy, SALES: Store, ACCOUNTANT: Calculator };

/** Dizayn: rol — ikonka bilan neytral belgi. */
function RoleBadge({ role }: { role: PlatformRole }) {
  const t = useTranslations("platform");
  return (
    <Badge tone="neutral" icon={ROLE_ICON[role]}>
      {t(`role_${role}`)}
    </Badge>
  );
}

function ContactCells({ email, phone }: { email: string | null | undefined; phone: string | null | undefined }) {
  return (
    <>
      <td className="max-w-[200px] truncate px-[12px] py-[10px]" title={email ?? undefined}>
        {email ?? <span className="text-text-secondary">—</span>}
      </td>
      <td className="whitespace-nowrap px-[12px] py-[10px] font-mono tabular-nums">
        {phone ?? <span className="text-text-secondary">—</span>}
      </td>
    </>
  );
}

/** Dizayn: ism bir qatorda; ostida — oʻz qatorida «Siz», boshqalarda login (taklifda e-pochta). */
function Person({ name, sub }: { name: string; sub: string }) {
  return (
    <div className="flex items-center gap-[10px]">
      <span className="inline-flex size-[32px] shrink-0 items-center justify-center rounded-full bg-primary-soft text-caption font-medium text-link">
        {initials(name)}
      </span>
      <span className="flex min-w-0 flex-col">
        <span className="truncate whitespace-nowrap font-medium text-text-primary" title={name}>
          {name}
        </span>
        <span className="truncate text-caption text-text-secondary">{sub}</span>
      </span>
    </div>
  );
}
