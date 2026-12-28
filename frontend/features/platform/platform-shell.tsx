"use client";

import {
  Bell,
  ChevronDown,
  ChevronRight,
  KeyRound,
  LifeBuoy,
  LogOut,
  Menu,
  PanelLeftClose,
  PanelLeftOpen,
  Search,
  ShieldCheck,
  X,
} from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import {
  useEffect,
  useRef,
  useState,
  useSyncExternalStore,
  useTransition,
  type FormEvent,
  type MouseEvent as ReactMouseEvent,
  type ReactNode,
} from "react";
import { Button } from "@/components/ui/button";
import { Icon, type LucideIcon } from "@/components/ui/icon";
import { useDialog } from "@/components/ui/use-dialog";
import { cn } from "@/lib/cn";
import { formatQuantity } from "@/lib/format";
import { LocaleMenu } from "@/features/auth/login-layout";
import { ChangePasswordModal } from "./change-password";
import { LOCALE_NAMES, LOCALES, writeLocaleCookie } from "@/i18n/config";
import { BACKUP_LOW, hasPlatformPermission, initials, staffName, usePlatformLogout, usePlatformMe, type PlatformMe } from "./api";
import {
  navGroupOf,
  navItemOf,
  platformNav,
  readCollapsed,
  subscribeCollapsed,
  writeCollapsed,
  type PlatformSection,
} from "./platform-nav";
import { PlatformSessionGuard } from "./session-guard";
import { useSupportTickets } from "./support-api";

export type { PlatformSection } from "./platform-nav";

/** Ochiq murojaatlar soni (menyu nishoni va bildirishnoma) — faqat «support.work». */
export function useSupportCounts(me: PlatformMe | undefined) {
  const enabled = hasPlatformPermission(me, "support.work");
  const q = useSupportTickets({ segment: "ALL" }, enabled);
  return { enabled, query: q, counts: enabled ? q.data?.counts : undefined };
}

/** Kirishdan oldingi sahifalar sarlavhasi: «100+ · Platforma», belgisi, til. */
function PublicHeader() {
  const t = useTranslations("platform");
  return (
    <header className="flex h-topbar items-center gap-[12px] border-b border-border bg-surface px-[16px] md:px-[24px]">
      <span className="text-section-title text-text-primary">100+</span>
      <span className="hidden text-body text-text-secondary sm:inline">· {t("brand")}</span>
      <span className="ml-[4px] hidden items-center gap-[6px] rounded-full bg-primary-soft px-[10px] py-[2px] text-caption font-medium text-link lg:inline-flex">
        <Icon icon={ShieldCheck} size={14} />
        {t("badge")}
      </span>
      <div className="ml-auto">
        <LocaleMenu />
      </div>
    </header>
  );
}

/**
 * SA-KARKAS: chap menyu (design/superadmin «Bosh sahifa» A/K) — toʻq yashil, guruhlar, faol band chap chiziq bilan;
 * pastda xodim (bosh harflar, rol, 2FA) va «Menyuni yigʻish». `mini` — 64 px, nomlar `title` da.
 */
function SidebarBody({
  me,
  active,
  mini,
  supportOpen,
  onToggle,
  onNavigate,
}: {
  me: PlatformMe | undefined;
  active?: PlatformSection;
  mini: boolean;
  supportOpen?: number;
  onToggle?: () => void;
  onNavigate?: () => void;
}) {
  const t = useTranslations("platform");
  const groups = platformNav(me);
  return (
    <>
      <div
        className={cn(
          "flex h-topbar shrink-0 items-center gap-[8px] border-b border-sidebar-item-active-bg",
          mini ? "justify-center px-0" : "px-[20px]",
        )}
      >
        <span className="text-subtitle text-on-solid">100+</span>
        {mini ? null : <span className="text-body text-sidebar-text">· {t("brand")}</span>}
      </div>
      <nav aria-label={t("navMain")} className="scrollbar-none flex flex-1 flex-col gap-[4px] overflow-y-auto px-[8px] py-[12px]">
        {groups.map((g, gi) => (
          <div
            key={g.title ?? gi}
            className={cn("flex flex-col gap-[4px]", mini && gi > 0 && "mt-[8px] border-t border-sidebar-item-active-bg pt-[8px]")}
          >
            {g.title && !mini ? <div className="px-[12px] pt-[12px] pb-[4px] text-caption text-sidebar-text">{t(g.title)}</div> : null}
            <ul className="flex flex-col gap-[4px]">
              {g.items.map((it) => {
                const isActive = active === it.key;
                const label = t(it.label);
                const badge = it.key === "support" && supportOpen ? supportOpen : 0;
                return (
                  <li key={it.key}>
                    <Link
                      href={it.href}
                      onClick={onNavigate}
                      aria-current={isActive ? "page" : undefined}
                      title={mini ? (badge ? `${label} · ${badge}` : label) : undefined}
                      className={cn(
                        "relative flex min-h-[36px] items-center gap-[12px] rounded-control py-[8px] text-body no-underline transition-colors duration-150 ease-out hover:no-underline focus-visible:outline-sidebar-active",
                        mini ? "justify-center px-0" : "px-[12px]",
                        isActive
                          ? "bg-sidebar-item-active-bg text-on-solid"
                          : "text-sidebar-text hover:bg-sidebar-item-active-bg hover:text-on-solid",
                      )}
                    >
                      {isActive ? <span aria-hidden className="absolute inset-y-[8px] left-0 w-[3px] bg-sidebar-active" /> : null}
                      <Icon icon={it.icon} size={20} />
                      <span className={cn("min-w-0 flex-1", mini && "sr-only")}>{label}</span>
                      {badge ? (
                        <span
                          aria-label={t("navOpenCount", { count: badge })}
                          className={cn(
                            "inline-flex h-[20px] min-w-[20px] items-center justify-center rounded-control bg-primary-soft px-[6px] text-caption font-semibold text-brand-900 tabular-nums",
                            mini && "absolute -top-[2px] right-[2px] h-[18px] min-w-[18px] px-[4px]",
                          )}
                        >
                          {badge > 99 ? "99+" : badge}
                        </span>
                      ) : null}
                    </Link>
                  </li>
                );
              })}
            </ul>
          </div>
        ))}
      </nav>
      <div className="flex flex-col gap-[4px] border-t border-sidebar-item-active-bg px-[8px] py-[12px]">
        {me ? (
          <div
            className={cn("flex items-center gap-[12px] py-[8px]", mini ? "justify-center px-0" : "px-[12px]")}
            title={mini ? staffName(me) : undefined}
          >
            <span className="flex size-[32px] shrink-0 items-center justify-center rounded-control bg-primary-soft text-caption font-semibold text-link">
              {initials(staffName(me)) || "·"}
            </span>
            {mini ? null : (
              <div className="flex min-w-0 flex-col">
                <span className="truncate text-body text-on-solid">{staffName(me)}</span>
                <div className="flex flex-wrap items-center gap-[8px] text-caption text-sidebar-text">
                  <span>{t(`role_${me.role}` as "role_OWNER")}</span>
                  <span className="flex items-center gap-[4px]">
                    <Icon icon={ShieldCheck} size={16} className="text-sidebar-active" />
                    {t("nav2fa")}
                  </span>
                </div>
              </div>
            )}
          </div>
        ) : null}
        {onToggle ? (
          <button
            type="button"
            onClick={onToggle}
            aria-label={mini ? t("navExpand") : t("navCollapse")}
            title={mini ? t("navExpand") : undefined}
            className={cn(
              "flex min-h-[36px] items-center gap-[12px] rounded-control py-[8px] text-left text-body text-sidebar-text hover:bg-sidebar-item-active-bg hover:text-on-solid",
              mini ? "justify-center px-0" : "px-[12px]",
            )}
          >
            <Icon icon={mini ? PanelLeftOpen : PanelLeftClose} size={20} />
            {mini ? null : t("navCollapse")}
          </button>
        ) : null}
      </div>
    </>
  );
}

/** Telefonda (<768 px) chapdan ochiladigan menyu (Esc, fon bosilsa yopiladi). */
function MobileSheet({ onClose, children }: { onClose: () => void; children: ReactNode }) {
  const t = useTranslations("platform");
  const ref = useDialog(true, onClose);
  return (
    <dialog
      ref={ref}
      aria-label={t("navMain")}
      onClick={(e: ReactMouseEvent<HTMLDialogElement>) => {
        if (e.target === e.currentTarget) onClose();
      }}
      className="my-0 mr-auto ml-0 h-full max-h-none w-sidebar max-w-[85vw] flex-col bg-brand-900 p-0 text-sidebar-text shadow-overlay open:flex backdrop:bg-overlay md:hidden"
    >
      <button
        type="button"
        aria-label={t("navClose")}
        onClick={onClose}
        className="absolute top-[10px] right-[8px] flex size-[36px] items-center justify-center rounded-control hover:bg-sidebar-item-active-bg hover:text-on-solid"
      >
        <Icon icon={X} size={20} />
      </button>
      {children}
    </dialog>
  );
}

/** Tashqariga bosilsa / Esc — yopiladigan ochiluvchi blok. */
function usePopover() {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpen(false);
    };
    document.addEventListener("mousedown", onDown);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("mousedown", onDown);
      document.removeEventListener("keydown", onKey);
    };
  }, [open]);
  return { open, setOpen, ref };
}

interface Notice {
  key: string;
  icon: LucideIcon;
  title: string;
  text: string;
  href?: string;
}

/** Bildirishnomalar: xodimning shaxsiy signallari — unga biriktirilgan ochiq murojaatlar va kam qolgan zaxira kodlar. */
function NotificationBell({ me, mine }: { me: PlatformMe; mine: number | undefined }) {
  const t = useTranslations("platform");
  const { open, setOpen, ref } = usePopover();
  const items: Notice[] = [];
  if (mine)
    items.push({
      key: "mine",
      icon: LifeBuoy,
      title: t("notifMineTitle"),
      text: t("notifMineText", { count: mine }),
      href: "/admin/support",
    });
  if (me.backupCodesLeft <= BACKUP_LOW)
    items.push({
      key: "backup",
      icon: KeyRound,
      title: t("backupLowTitle"),
      text: t("backupLowText", { count: formatQuantity(me.backupCodesLeft) }),
    });
  return (
    <div ref={ref} className="relative">
      <button
        type="button"
        aria-label={items.length ? t("notifTitleCount", { count: items.length }) : t("notifTitle")}
        aria-expanded={open}
        aria-haspopup="dialog"
        onClick={() => setOpen((o) => !o)}
        className={cn(
          "relative flex size-[36px] items-center justify-center rounded-control text-text-secondary hover:bg-background hover:text-text-primary",
          open && "bg-background",
        )}
      >
        <Icon icon={Bell} size={20} />
        {items.length ? (
          <span className="absolute top-[2px] right-[2px] flex h-[16px] min-w-[16px] items-center justify-center rounded-full bg-danger-bg px-[4px] text-caption font-semibold text-danger tabular-nums">
            {items.length}
          </span>
        ) : null}
      </button>
      {open ? (
        <div
          role="dialog"
          aria-label={t("notifTitle")}
          className="absolute right-0 z-20 mt-[6px] w-[320px] max-w-[calc(100vw-24px)] overflow-hidden rounded-card border border-border bg-surface shadow-overlay"
        >
          <div className="border-b border-border px-[16px] py-[12px] text-subtitle">{t("notifTitle")}</div>
          {items.length === 0 ? (
            <div className="flex flex-col items-center gap-[8px] px-[16px] py-[24px] text-center">
              <Icon icon={Bell} size={20} className="text-text-secondary" />
              <p className="text-body text-text-secondary">{t("notifEmpty")}</p>
            </div>
          ) : (
            <ul>
              {items.map((n) => {
                const body = (
                  <>
                    <Icon icon={n.icon} size={20} className="mt-[2px] shrink-0 text-link" />
                    <span className="flex min-w-0 flex-col">
                      <span className="text-body font-medium text-text-primary">{n.title}</span>
                      <span className="text-table text-text-secondary">{n.text}</span>
                    </span>
                  </>
                );
                return (
                  <li key={n.key} className="border-b border-border last:border-b-0">
                    {n.href ? (
                      <Link
                        href={n.href}
                        onClick={() => setOpen(false)}
                        className="flex gap-[12px] px-[16px] py-[12px] hover:bg-table-header hover:no-underline"
                      >
                        {body}
                      </Link>
                    ) : (
                      <div className="flex gap-[12px] px-[16px] py-[12px]">{body}</div>
                    )}
                  </li>
                );
              })}
            </ul>
          )}
        </div>
      ) : null}
    </div>
  );
}

/** Profil menyusi: xodim, til, chiqish. */
function ProfileMenu({ me }: { me: PlatformMe }) {
  const t = useTranslations("platform");
  const locale = useLocale();
  const router = useRouter();
  const logout = usePlatformLogout();
  const [pending, startTransition] = useTransition();
  const { open, setOpen, ref } = usePopover();
  const [changing, setChanging] = useState(false);
  return (
    <div ref={ref} className="relative">
      <ChangePasswordModal open={changing} onClose={() => setChanging(false)} />
      <button
        type="button"
        aria-label={t("profileMenu")}
        aria-haspopup="menu"
        aria-expanded={open}
        onClick={() => setOpen((o) => !o)}
        className="flex items-center gap-[4px] rounded-control p-[2px] hover:bg-background"
      >
        <span className="flex size-[32px] items-center justify-center rounded-control bg-primary-soft text-caption font-semibold text-link">
          {initials(staffName(me)) || "·"}
        </span>
        <Icon icon={ChevronDown} className="text-text-secondary" />
      </button>
      {open ? (
        <div
          role="menu"
          className="absolute right-0 z-20 mt-[6px] w-[240px] overflow-hidden rounded-card border border-border bg-surface py-[4px] shadow-overlay"
        >
          <div className="border-b border-border px-[14px] pt-[6px] pb-[10px]">
            <div className="truncate text-body font-medium">{staffName(me)}</div>
            {me.fullName ? <div className="truncate text-caption text-text-secondary">{me.login}</div> : null}
            <div className="text-caption text-text-secondary">{t(`role_${me.role}` as "role_OWNER")}</div>
          </div>
          <div className="px-[14px] pt-[8px] pb-[4px] text-caption text-text-secondary">{t("profileLanguage")}</div>
          {LOCALES.map((l) => (
            <button
              key={l}
              type="button"
              role="menuitemradio"
              aria-checked={l === locale}
              disabled={pending}
              onClick={() => {
                setOpen(false);
                if (l === locale) return;
                writeLocaleCookie(l);
                startTransition(() => router.refresh());
              }}
              className={cn(
                "flex w-full items-center px-[14px] py-[8px] text-left text-body hover:bg-table-header",
                l === locale && "font-medium text-link",
              )}
            >
              {LOCALE_NAMES[l]}
            </button>
          ))}
          <div className="mt-[4px] border-t border-border pt-[4px]">
            <button
              type="button"
              role="menuitem"
              onClick={() => {
                setOpen(false);
                setChanging(true);
              }}
              className="flex w-full items-center gap-[8px] px-[14px] py-[8px] text-left text-body hover:bg-table-header"
            >
              <Icon icon={KeyRound} className="text-text-secondary" />
              {t("changePassword")}
            </button>
            <button
              type="button"
              role="menuitem"
              disabled={logout.isPending}
              onClick={() => logout.mutate(undefined, { onSettled: () => router.replace("/admin/login") })}
              className="flex w-full items-center gap-[8px] px-[14px] py-[8px] text-left text-body hover:bg-table-header"
            >
              <Icon icon={LogOut} className="text-text-secondary" />
              {t("logout")}
            </button>
          </div>
        </div>
      ) : null}
    </div>
  );
}

/** Ustki qatordagi qidiruv: Ctrl K (⌘K) — fokus; Enter — kompaniyalar roʻyxatida (nomi yoki STIR) qidirish. */
function TopSearch() {
  const t = useTranslations("platform");
  const router = useRouter();
  const [q, setQ] = useState("");
  const ref = useRef<HTMLInputElement>(null);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        ref.current?.focus();
        ref.current?.select();
      }
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, []);
  function submit(e: FormEvent) {
    e.preventDefault();
    const v = q.trim();
    router.push(v ? `/admin/companies?q=${encodeURIComponent(v)}` : "/admin/companies");
  }
  return (
    <form role="search" onSubmit={submit} className="w-full max-w-[400px]">
      <label className="flex h-[36px] items-center gap-[8px] rounded-control border border-border bg-surface px-[12px] focus-within:border-primary">
        <Icon icon={Search} className="shrink-0 text-text-secondary" />
        <span className="sr-only">{t("topSearchLabel")}</span>
        <input
          ref={ref}
          type="search"
          value={q}
          onChange={(e) => setQ(e.target.value)}
          placeholder={t("topSearchPh")}
          className="min-w-0 flex-1 bg-transparent text-body outline-none placeholder:text-text-secondary"
        />
        <kbd className="shrink-0 rounded-sm border border-border px-[4px] font-sans text-caption text-text-secondary">Ctrl K</kbd>
      </label>
    </form>
  );
}

/** Super admin paneli: chap menyu + ustki qator (breadcrumb, qidiruv, bildirishnoma, profil) + sahifa. Kirishdan oldin — faqat sarlavha. */
export function PlatformPage({
  login,
  active,
  title,
  children,
}: {
  login?: string;
  active?: PlatformSection;
  /** Breadcrumb oxiri (boʻlimdan chuqurroq sahifa — masalan, kompaniya nomi). */
  title?: string;
  children: ReactNode;
}) {
  if (!login) {
    return (
      <div className="flex min-h-dvh flex-col bg-background text-text-primary">
        <PublicHeader />
        <main className="flex flex-1 flex-col">{children}</main>
      </div>
    );
  }
  return (
    <SignedInPage active={active} title={title}>
      {children}
    </SignedInPage>
  );
}

function SignedInPage({ active, title, children }: { active?: PlatformSection; title?: string; children: ReactNode }) {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const { counts } = useSupportCounts(me.data);
  // Yigʻilgan holat localStorage’da (serverda — ochiq)
  const collapsed = useSyncExternalStore(subscribeCollapsed, readCollapsed, () => false);
  const [sheet, setSheet] = useState(false);
  const toggle = () => writeCollapsed(!collapsed);
  const section = active ? navItemOf(active) : undefined;
  const crumbs: { label: string; href?: string }[] = [{ label: t("brand"), href: "/admin" }];
  const group = active ? navGroupOf(active) : null;
  if (group) crumbs.push({ label: t(group) });
  if (section) crumbs.push({ label: t(section.label), href: title ? section.href : undefined });
  if (title) crumbs.push({ label: title });
  const canSearch = hasPlatformPermission(me.data, "companies.view");
  return (
    <div className="flex h-dvh bg-background text-text-primary">
      <aside
        className={cn(
          "hidden shrink-0 flex-col bg-brand-900 text-sidebar-text md:flex print:hidden",
          collapsed ? "w-sidebar-collapsed" : "w-sidebar",
        )}
      >
        <SidebarBody me={me.data} active={active} mini={collapsed} supportOpen={counts?.all} onToggle={toggle} />
      </aside>
      {sheet ? (
        <MobileSheet onClose={() => setSheet(false)}>
          <SidebarBody me={me.data} active={active} mini={false} supportOpen={counts?.all} onNavigate={() => setSheet(false)} />
        </MobileSheet>
      ) : null}
      <div className="flex min-w-0 flex-1 flex-col">
        <header className="flex h-topbar shrink-0 items-center gap-[8px] border-b border-border bg-surface px-[12px] md:gap-[16px] md:px-[24px] print:hidden">
          <button
            type="button"
            aria-label={t("navOpen")}
            aria-expanded={sheet}
            onClick={() => setSheet(true)}
            className="flex size-[36px] shrink-0 items-center justify-center rounded-control hover:bg-background md:hidden"
          >
            <Icon icon={Menu} size={20} />
          </button>
          <nav aria-label={t("breadcrumb")} className="min-w-0 flex-1 lg:flex-none">
            <ol className="flex min-w-0 items-center gap-[8px] text-body">
              {crumbs.map((c, i) => {
                const last = i === crumbs.length - 1;
                return (
                  <li key={i} className={cn("flex min-w-0 items-center gap-[8px]", !last && "max-md:hidden")}>
                    {c.href && !last ? (
                      <Link href={c.href} className="truncate text-text-secondary hover:text-text-primary">
                        {c.label}
                      </Link>
                    ) : (
                      <span aria-current={last ? "page" : undefined} className="truncate text-text-primary">
                        {c.label}
                      </span>
                    )}
                    {last ? null : <Icon icon={ChevronRight} className="shrink-0 text-text-secondary" />}
                  </li>
                );
              })}
            </ol>
          </nav>
          {canSearch ? (
            <div className="hidden min-w-0 flex-1 justify-center lg:flex">
              <TopSearch />
            </div>
          ) : null}
          <div className="ml-auto flex shrink-0 items-center gap-[4px] md:gap-[12px]">
            {canSearch ? (
              <Button
                variant="icon"
                icon={Search}
                aria-label={t("topSearchLabel")}
                className="lg:hidden"
                onClick={() => router.push("/admin/companies")}
              />
            ) : null}
            <span className="hidden items-center gap-[6px] rounded-control bg-brand-900 px-[8px] py-[4px] text-caption font-semibold text-on-solid xl:inline-flex">
              <Icon icon={ShieldCheck} size={14} className="text-sidebar-active" />
              {t("badge")}
            </span>
            {me.data ? <NotificationBell me={me.data} mine={counts?.mine} /> : null}
            {me.data ? <ProfileMenu me={me.data} /> : null}
          </div>
        </header>
        <main className="flex min-h-0 flex-1 flex-col overflow-y-auto">
          <PlatformSessionGuard />
          {children}
        </main>
      </div>
    </div>
  );
}
