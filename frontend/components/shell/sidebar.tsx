"use client";

import { ChevronDown, ChevronRight, ChevronsUpDown, Languages, LogOut, PanelLeftClose, PanelLeftOpen, Star, User } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { Avatar } from "@/components/ui/avatar";
import { cn } from "@/lib/cn";
import { useLogout, useMe } from "@/features/auth/session";
import { useBranchStore } from "@/lib/stores/branch";
import { useNavBadges, type NavBadge } from "./nav-badges";
import { LOCALE_NAMES, LOCALES, writeLocaleCookie, type Locale } from "@/i18n/config";
import { useSidebarStore } from "@/lib/stores/sidebar";
import { BrandSquare } from "./brand-logo";
import { LANG_CODE } from "./language-chip";
import { useFeature } from "@/features/auth/use-feature";
import { navPermissions } from "@/features/support-access/support-session";
import { useSupportActive } from "@/features/support-access/support-session-banner";
import { isNavActive, navigationFor, type NavItem } from "./nav";
import { toggleFavorite, useProfile, useToggleFavorite } from "@/features/profile/api";

/**
 * Sidebar (prototip `100plus ERP`): fon brand-900; guruhlar yigʻiladi (chevron), faol band — sidebar-active rangli ikonka va chap chiziq.
 * Kenglik: ≥1280 px — 240 px (yoki «Sidebarʼni yigʻish» bilan 64 px); 768–1279 px — 64 px (faqat ikonka, nom — `title`);
 * <768 px — yashirin, menyu yuqori paneldagi tugma orqali chapdan ochiladi (`MobileNav`). Pastda — foydalanuvchi menyusi.
 */
export function Sidebar() {
  const collapsed = useSidebarStore((s) => s.collapsed);
  return (
    <aside
      className={cn(
        "hidden w-sidebar-collapsed shrink-0 flex-col bg-brand-900 text-sidebar-text md:flex print:hidden",
        !collapsed && "xl:w-sidebar",
      )}
    >
      <SidebarContent variant="rail" />
    </aside>
  );
}

/** `rail` — chap ustun (768–1279 px da yoki yigʻilganda ixcham); `sheet` — telefondagi ochiladigan menyu (har doim toʻliq). */
export function SidebarContent({ variant, onNavigate }: { variant: "rail" | "sheet"; onNavigate?: () => void }) {
  const pathname = usePathname();
  const router = useRouter();
  const me = useMe();
  const logout = useLogout();
  const t = useTranslations();
  const locale = useLocale();
  const { collapsed, setCollapsed, open, toggleGroup } = useSidebarStore();
  const [menu, setMenu] = useState(false);
  const menuRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!menu) return;
    const onDoc = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) setMenu(false);
    };
    document.addEventListener("mousedown", onDoc);
    return () => document.removeEventListener("mousedown", onDoc);
  }, [menu]);
  const selectedBranch = useBranchStore((s) => s.branchId);
  const { badges, company, logo } = useNavBadges(me.data ? (me.data.allBranches ? (selectedBranch ?? null) : null) : undefined);
  const rail = variant === "rail";
  const v2 = useFeature("new_features");
  const support = useSupportActive() === true;
  const groups = navigationFor(navPermissions(me.data?.permissions, support), me.data?.role.home ?? "", v2, me.data?.modules);
  const profile = useProfile();
  const toggleFav = useToggleFavorite();
  const favEnabled = Boolean(profile.data);
  const favs = profile.data?.favorites ?? [];
  const allItems = groups.flatMap((g) => g.items);
  const favItems = favs.flatMap((k) => allItems.filter((i) => i.key === k));
  // Ixcham koʻrinish: 768–1279 px da har doim, ≥1280 da — yigʻilganda
  const mini = rail && collapsed;
  const compact = (always: string, belowXl: string) => (rail ? (mini ? always : belowXl) : "");
  const setLocale = (l: Locale) => {
    if (l === locale) return;
    writeLocaleCookie(l);
    setMenu(false);
    router.refresh();
  };
  const renderItem = (item: NavItem) => {
    const active = isNavActive(pathname, item);
    const Icon = item.icon;
    const label = t(`nav.${item.key}`);
    const badge: NavBadge | null | undefined = badges[item.key];
    return (
      <li key={item.key} className="group/item relative">
        <Link
          href={item.href}
          aria-current={active ? "page" : undefined}
          title={rail ? (badge ? `${label} · ${badge.count}` : label) : undefined}
          onClick={onNavigate}
          className={cn(
            "relative flex items-center gap-2.5 rounded-card px-2.5 text-[13.5px] transition-colors duration-150 ease-out focus-visible:outline-sidebar-active",
            rail ? cn("h-[34px]", compact("justify-center px-0", "max-xl:justify-center max-xl:px-0")) : "h-12",
            active ? "bg-sidebar-active/10 font-medium text-white" : "hover:bg-white/5 hover:text-white",
          )}
        >
          {active ? <span aria-hidden className="absolute inset-y-2 -left-2.5 w-[3px] rounded-r-[3px] bg-sidebar-active" /> : null}
          <Icon
            size={18}
            strokeWidth={1.5}
            aria-hidden
            className={cn("shrink-0", active ? "text-sidebar-active" : "text-sidebar-text/85")}
          />
          <span className={cn("min-w-0 flex-1 truncate", compact("sr-only", "max-xl:sr-only"))}>{label}</span>
          {badge ? (
            <span
              aria-label={t("shell.badge", { count: badge.count })}
              className={cn(
                "h-[18px] min-w-[18px] shrink-0 rounded-full px-1.5 text-center text-[11px] leading-[18px] font-semibold",
                badge.danger ? "bg-danger-bg text-danger" : "bg-warning-bg text-warning",
                compact("absolute top-0.5 right-0.5 px-1", "max-xl:absolute max-xl:top-0.5 max-xl:right-0.5 max-xl:px-1"),
              )}
            >
              {badge.count > 99 ? "99+" : badge.count}
            </span>
          ) : null}
        </Link>
        {favEnabled ? (
          <button
            type="button"
            aria-pressed={favs.includes(item.key)}
            aria-label={favs.includes(item.key) ? t("shell.favRemove", { name: label }) : t("shell.favAdd", { name: label })}
            onClick={() => toggleFav.mutate(toggleFavorite(favs, item.key))}
            className={cn(
              "absolute top-1/2 right-1.5 flex size-7 -translate-y-1/2 items-center justify-center rounded-control text-sidebar-text/80 hover:bg-white/10 hover:text-white focus-visible:opacity-100",
              favs.includes(item.key) ? "opacity-100" : "opacity-0 group-hover/item:opacity-100",
              badge && "hidden",
              compact("hidden", "max-xl:hidden"),
            )}
          >
            <Star size={14} strokeWidth={1.5} aria-hidden className={favs.includes(item.key) ? "fill-current text-warning" : undefined} />
          </button>
        ) : null}
      </li>
    );
  };
  return (
    <>
      <div
        className={cn(
          "flex h-topbar shrink-0 items-center gap-3 px-5",
          compact("justify-center px-0", "max-xl:justify-center max-xl:px-0"),
        )}
      >
        {logo ? (
          // eslint-disable-next-line @next/next/no-img-element -- kompaniya logotipi serverdan (PNG/SVG)
          <img src={logo} alt="" className="size-8 shrink-0 rounded-control bg-white object-contain" />
        ) : (
          <BrandSquare size={32} onDark />
        )}
        <span className={cn("flex min-w-0 flex-col", compact("hidden", "max-xl:hidden"))}>
          <span className="text-subtitle leading-5 text-white">100+</span>
          {company ? <span className="truncate text-[11px] leading-[14px] text-sidebar-text/75">{company}</span> : null}
        </span>
      </div>
      <nav
        aria-label={t("shell.mainMenu")}
        className={cn("scrollbar-none flex-1 overflow-y-auto px-3 pb-4", compact("px-2", "max-xl:px-2"))}
      >
        {favItems.length > 0 ? (
          <div className="mt-2 flex flex-col gap-0.5">
            <div
              className={cn(
                "mt-2 flex h-7 items-center gap-1.5 px-2.5 text-[11px] font-medium tracking-[0.04em] text-sidebar-text/90",
                compact("sr-only", "max-xl:sr-only"),
              )}
            >
              <Star size={12} strokeWidth={1.5} aria-hidden />
              {t("shell.favorites")}
            </div>
            <ul aria-label={t("shell.favorites")} className="flex flex-col gap-0.5">
              {favItems.map((item) => renderItem(item))}
            </ul>
          </div>
        ) : null}
        {groups.map((group, gi) => {
          const hasActive = group.items.some((i) => isNavActive(pathname, i));
          const key = group.key;
          // U7: joriy sahifa guruhi doim ochiq; qolganlari — eslab qolingan holat
          const isOpen = !key || hasActive || (open[key] ?? false);
          return (
            <div key={key ?? gi} className="mt-1 flex flex-col gap-0.5 first:mt-2">
              {key ? (
                <button
                  type="button"
                  aria-expanded={isOpen}
                  onClick={() => toggleGroup(key, isOpen)}
                  className={cn(
                    "mt-2 flex h-7 w-full items-center justify-between rounded-control px-2.5 text-[11px] font-medium tracking-[0.04em] text-sidebar-text/90 transition-colors hover:text-sidebar-text",
                    compact("sr-only", "max-xl:sr-only"),
                  )}
                >
                  <span className="truncate">{t(`navGroups.${key}`)}</span>
                  {isOpen ? (
                    <ChevronDown size={14} strokeWidth={1.5} aria-hidden />
                  ) : (
                    <ChevronRight size={14} strokeWidth={1.5} aria-hidden />
                  )}
                </button>
              ) : null}
              <ul className={cn("flex flex-col gap-0.5", !isOpen && (rail ? (mini ? "" : "xl:hidden") : "hidden"))}>
                {group.items.map((item) => renderItem(item))}
              </ul>
            </div>
          );
        })}
      </nav>
      {me.data ? (
        <div ref={menuRef} className="relative flex shrink-0 flex-col gap-0.5 border-t border-white/5 px-2.5 pt-2 pb-2.5">
          {menu ? (
            <div
              role="menu"
              aria-label={t("shell.userMenu")}
              className="absolute bottom-full left-2.5 z-60 mb-1 w-[220px] rounded-modal border border-border bg-surface p-1 text-text-primary shadow-overlay"
            >
              <div className="mb-1 border-b border-border px-2.5 pt-2 pb-2.5">
                <div className="truncate text-[13px] font-medium">{me.data.fullName}</div>
                <div className="truncate text-caption text-text-secondary">{me.data.login}</div>
              </div>
              <Link
                role="menuitem"
                href="/profile"
                onClick={() => (setMenu(false), onNavigate?.())}
                className="flex h-8 w-full items-center gap-2 rounded-control px-2 text-[13px] hover:bg-table-header"
              >
                <User size={16} strokeWidth={1.5} aria-hidden className="text-text-secondary" />
                {t("shell.profile")}
              </Link>
              <div className="flex h-8 w-full items-center gap-2 px-2 text-[13px]">
                <Languages size={16} strokeWidth={1.5} aria-hidden className="text-text-secondary" />
                <span className="flex-1">{t("shell.language")}</span>
                {LOCALES.map((l) => (
                  <button
                    key={l}
                    type="button"
                    role="menuitemradio"
                    aria-checked={l === locale}
                    title={LOCALE_NAMES[l]}
                    onClick={() => setLocale(l)}
                    className={cn(
                      "h-6 rounded-sm px-1.5 text-caption",
                      l === locale ? "bg-primary-soft font-medium text-link" : "text-text-secondary hover:bg-table-header",
                    )}
                  >
                    {LANG_CODE[l]}
                  </button>
                ))}
              </div>
              <div className="my-1 h-px bg-border" />
              <button
                role="menuitem"
                type="button"
                disabled={logout.isPending}
                onClick={() => logout.mutate(undefined, { onSettled: () => router.replace("/login?out=1") })}
                className="flex h-8 w-full items-center gap-2 rounded-control px-2 text-left text-[13px] text-danger hover:bg-danger-bg"
              >
                <LogOut size={16} strokeWidth={1.5} aria-hidden />
                {t("shell.logout")}
              </button>
            </div>
          ) : null}
          <button
            type="button"
            aria-haspopup="menu"
            aria-expanded={menu}
            aria-label={t("shell.userMenu")}
            onClick={() => setMenu((m) => !m)}
            className={cn(
              "flex h-12 w-full items-center gap-2.5 rounded-card px-2 text-left transition-colors hover:bg-white/5 focus-visible:outline-sidebar-active",
              compact("justify-center px-0", "max-xl:justify-center max-xl:px-0"),
            )}
          >
            <Avatar name={me.data.fullName} decorative />
            <span className={cn("flex min-w-0 flex-1 flex-col", compact("hidden", "max-xl:hidden"))}>
              <span className="truncate text-[13px] leading-[17px] text-white">{me.data.fullName}</span>
              <span className="truncate text-caption text-sidebar-text/75">{me.data.role.name}</span>
            </span>
            <ChevronsUpDown
              size={16}
              strokeWidth={1.5}
              aria-hidden
              className={cn("text-sidebar-text/75", compact("hidden", "max-xl:hidden"))}
            />
          </button>
          {rail ? (
            <button
              type="button"
              onClick={() => setCollapsed(!collapsed)}
              title={collapsed ? t("shell.expand") : t("shell.collapse")}
              className={cn(
                "hidden h-[30px] w-full items-center gap-2.5 rounded-card px-2.5 text-caption text-sidebar-text/75 transition-colors hover:bg-white/5 hover:text-white xl:flex",
                mini && "justify-center px-0",
              )}
            >
              {collapsed ? (
                <PanelLeftOpen size={16} strokeWidth={1.5} aria-hidden />
              ) : (
                <PanelLeftClose size={16} strokeWidth={1.5} aria-hidden />
              )}
              <span className={cn("truncate", mini && "sr-only")}>{collapsed ? t("shell.expand") : t("shell.collapse")}</span>
            </button>
          ) : null}
        </div>
      ) : null}
    </>
  );
}
