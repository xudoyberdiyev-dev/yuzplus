import { Activity, Building2, House, Layers, LifeBuoy, Receipt, ScrollText, Settings, UserCog, type LucideIcon } from "lucide-react";
import { hasPlatformPermission, type PlatformMe } from "./api";

/** Super admin paneli boʻlimlari (faol menyu bandi va breadcrumb uchun). */
export type PlatformSection = "home" | "companies" | "support" | "tariffs" | "billing" | "health" | "audit" | "staff" | "settings";

export interface PlatformNavItem {
  key: PlatformSection;
  href: string;
  /** `platform` nomlar fazosidagi kalit. */
  label: "navHome" | "companiesTitle" | "supNav" | "navTariffs" | "navBilling" | "navHealth" | "auditTitle" | "navStaff" | "settingsNav";
  icon: LucideIcon;
  perm: string;
}

export interface PlatformNavGroup {
  /** Guruh sarlavhasi kaliti (`null` — sarlavhasiz birinchi guruh). */
  title: "navGroupClients" | "navGroupFinance" | "navGroupSystem" | "navGroupAdmin" | null;
  items: PlatformNavItem[];
}

/**
 * SA-KARKAS: chap menyu (design/superadmin «Bosh sahifa» A/K): Bosh sahifa · Mijozlar · Moliya · Tizim · Boshqaruv.
 * «Tariflar va modullar» (`tariffs.view`) va «Platforma holati» (`system.health`) — faqat koʻrish sahifalari.
 */
const NAV: readonly PlatformNavGroup[] = [
  { title: null, items: [{ key: "home", href: "/admin", label: "navHome", icon: House, perm: "home.view" }] },
  {
    title: "navGroupClients",
    items: [
      { key: "companies", href: "/admin/companies", label: "companiesTitle", icon: Building2, perm: "companies.view" },
      { key: "support", href: "/admin/support", label: "supNav", icon: LifeBuoy, perm: "support.work" },
    ],
  },
  {
    title: "navGroupFinance",
    items: [
      { key: "tariffs", href: "/admin/tariffs", label: "navTariffs", icon: Layers, perm: "tariffs.view" },
      { key: "billing", href: "/admin/billing", label: "navBilling", icon: Receipt, perm: "billing.view" },
    ],
  },
  {
    title: "navGroupSystem",
    items: [
      { key: "health", href: "/admin/health", label: "navHealth", icon: Activity, perm: "system.health" },
      { key: "audit", href: "/admin/audit", label: "auditTitle", icon: ScrollText, perm: "audit.view" },
    ],
  },
  {
    title: "navGroupAdmin",
    items: [
      { key: "staff", href: "/admin/staff", label: "navStaff", icon: UserCog, perm: "staff.manage" },
      { key: "settings", href: "/admin/settings/announcements", label: "settingsNav", icon: Settings, perm: "settings.manage" },
    ],
  },
];

/** Rol ruxsatlari boʻyicha menyu (tekshiruv baribir serverda). `me` hali yuklanmagan boʻlsa — boʻsh (bandlar «miltillamasin»). */
export function platformNav(me: Pick<PlatformMe, "permissions"> | undefined): PlatformNavGroup[] {
  if (!me) return [];
  return NAV.map((g) => ({ ...g, items: g.items.filter((i) => hasPlatformPermission(me, i.perm)) })).filter((g) => g.items.length > 0);
}

/** Boʻlimning menyu bandi (breadcrumb uchun). */
export function navItemOf(section: PlatformSection): PlatformNavItem | undefined {
  return NAV.flatMap((g) => g.items).find((i) => i.key === section);
}

/**
 * Breadcrumb’dagi guruh nomi (dizayn: «Platforma › Moliya › Toʻlovlar…»). Bosh sahifa, «Kompaniyalar» va «Sozlamalar» — guruhsiz
 * (dizaynda «Platforma › Kompaniyalar», «Platforma › Sozlamalar › Shablonlar»).
 */
export function navGroupOf(section: PlatformSection): PlatformNavGroup["title"] {
  if (section === "companies" || section === "settings") return null;
  return NAV.find((g) => g.items.some((i) => i.key === section))?.title ?? null;
}

export const SIDEBAR_STORAGE = "yuzplus.platform.sidebarCollapsed";

const listeners = new Set<() => void>();
/** localStorage ishlamasa (maxfiy rejim, toʻla xotira) — faqat shu sahifa davomida eslab qolinadi. */
let memory = false;

/** Yigʻilgan holat — localStorage’dan, try/catch bilan. */
export function readCollapsed(): boolean {
  try {
    const v = window.localStorage.getItem(SIDEBAR_STORAGE);
    return v === null ? memory : v === "1";
  } catch {
    return memory;
  }
}

export function writeCollapsed(v: boolean): void {
  memory = v;
  try {
    window.localStorage.setItem(SIDEBAR_STORAGE, v ? "1" : "0");
  } catch {
    // saqlab boʻlmasa — `memory` da qoladi
  }
  listeners.forEach((l) => l());
}

/** `useSyncExternalStore` uchun: boshqa tabda oʻzgarsa ham yangilanadi. */
export function subscribeCollapsed(cb: () => void): () => void {
  listeners.add(cb);
  window.addEventListener("storage", cb);
  return () => {
    listeners.delete(cb);
    window.removeEventListener("storage", cb);
  };
}
