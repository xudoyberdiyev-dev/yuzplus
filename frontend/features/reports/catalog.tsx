"use client";

import {
  ArrowLeftRight,
  CalendarClock,
  ChartColumn,
  Factory,
  FileCheck2,
  HandCoins,
  Hourglass,
  Lock,
  type LucideIcon,
  Package,
  ReceiptText,
  Scale,
  ScanBarcode,
  ScrollText,
  Star,
  Timer,
  TrendingUp,
  Target,
  Undo2,
  UserCheck,
  Users,
  Wallet,
} from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { EmptyState, ForbiddenState } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { moduleShown, type ModuleKey } from "@/features/auth/use-feature";
import { toast } from "@/components/ui/toast";
import { favoriteEntries } from "@/lib/report-prefs";
import { useReportPrefs, useToggleFavorite } from "./prefs-api";
import { MyReports } from "./saved-reports";

export type ReportKey =
  | "sales"
  | "gross-profit"
  | "profit-loss"
  | "debt-collection"
  | "cash-flow"
  | "plan-fact"
  | "stock-health"
  | "stuck-orders"
  | "products"
  | "returns"
  | "expenses"
  | "branch-sales"
  | "operators"
  | "supplier-staff"
  | "supplier-company"
  | "accountants"
  | "pickers"
  | "markers"
  | "marking-codes"
  | "customer-debts"
  | "supplier-debts"
  | "reconciliations"
  | "expiry"
  | "audit";

/** Prototip Reports katalogi guruhlari: Savdo; Guruh ichidagi; Xodimlar va taʼminot; Boshqa boʻlimlardagi hisobotlar. */
export type ReportGroup = "sales" | "group" | "staff" | "other";
/** «Boshqa boʻlimlardagi» kartaning boʻlimi (pastki oʻng burchakda «Ombor →»). */
export type ReportSection = "wh" | "money" | "admin";

/** `title`/`description` — uz-Latn (Ctrl+K qidiruvi uchun); UI tarjimasi `reports.catalog.items.<key>` dan. */
export interface ReportEntry {
  key: ReportKey;
  group: ReportGroup;
  icon: LucideIcon;
  title: string;
  description: string;
  /** Hali qurilmagan boʻlsa — null. */
  href: string | null;
  anyOf: string[];
  /** Qoʻshimcha majburiy kalitlar (masalan, tannarxdagi hisobot uchun prices.cost). */
  allOf?: string[];
  /** «Tannarx» belgisi (qulf) — faqat prices.cost bilan ochiladi. */
  cost?: boolean;
  section?: ReportSection;
  /** KS1: kompaniya moduli oʻchiq boʻlsa hisobot koʻrsatilmaydi. */
  module?: ModuleKey;
}

const REPORT_KEYS = ["reports.all", "reports.view"];

/** Hisobotlar katalogi (SPEC 2, 8; prototip Reports). Ruxsat — reports.* kalitlari; boshqa boʻlim sahifalari — oʻsha sahifa ruxsati. */
export const REPORTS: ReportEntry[] = [
  {
    key: "sales",
    group: "sales",
    icon: ChartColumn,
    title: "Savdo",
    description: "Tasdiqlangan sotuvlar va qaytarishlar — filial, mijoz, operator, kun kesimida; chegirma ustuni.",
    href: "/reports/sales",
    anyOf: ["reports.all", "reports.view", "reports.own"],
  },
  {
    key: "gross-profit",
    group: "sales",
    icon: TrendingUp,
    title: "Yalpi foyda",
    description: "Sof savdo minus sotilgan partiyalar tannarxi, marja va ustama.",
    href: "/reports/products",
    anyOf: REPORT_KEYS,
    allOf: ["prices.cost"],
    cost: true,
  },
  {
    key: "profit-loss",
    group: "sales",
    icon: Scale,
    title: "Foyda va zarar",
    description: "Oylar kesimida: savdo − tannarx = yalpi foyda, − xarajatlar = sof foyda; oy oxiri taxmini.",
    href: "/reports/director/profit-loss",
    anyOf: REPORT_KEYS,
    allOf: ["prices.cost"],
    cost: true,
  },
  {
    key: "debt-collection",
    group: "sales",
    icon: HandCoins,
    title: "Qarz va undirish",
    description: "Muddati oʻtgan qarz, DSO, xavfli mijozlar va qarz manbai: operator qarzga bergan / haydovchi pulni olmagan.",
    href: "/reports/director/debt-collection",
    anyOf: REPORT_KEYS,
    allOf: ["cdebt.view"],
  },
  {
    key: "cash-flow",
    group: "sales",
    icon: Wallet,
    title: "Pul oqimi prognozi",
    description: "Keyingi 30/60/90 kun kunma-kun pul qoldigʻi, pul yetmaydigan kun va katta toʻlov/tushumlar.",
    href: "/reports/director/cash-flow",
    anyOf: REPORT_KEYS,
    allOf: ["cdebt.view", "sdebt.view", "cash.view"],
  },
  {
    key: "plan-fact",
    group: "sales",
    icon: Target,
    title: "Reja va fakt",
    description: "Oy rejasi va fakt, oy oxiri prognozi, kerakli temp; filiallar, operatorlar, zonalar va ishlab chiqaruvchilar kesimida.",
    href: "/reports/director/plan-fact",
    anyOf: REPORT_KEYS,
  },
  {
    key: "stock-health",
    group: "sales",
    icon: Package,
    title: "Ombor salomatligi",
    description: "Ombor qiymati, aylanish, oʻlik tovar va muddatigacha sotilib ulgurmaydigan partiyalar.",
    href: "/reports/director/stock-health",
    anyOf: REPORT_KEYS,
    allOf: ["prices.cost"],
    cost: true,
  },
  {
    key: "stuck-orders",
    group: "sales",
    icon: Hourglass,
    title: "Turib qolgan buyurtmalar",
    description: "Chegaradan uzoq kutayotgan buyurtmalar: toʻxtatish sababi, soni va oʻrtacha kutish (kun).",
    href: "/reports/stuck-orders",
    anyOf: REPORT_KEYS,
  },
  {
    key: "products",
    group: "sales",
    icon: Package,
    title: "Mahsulotlar savdosi",
    description: "Dona va sof savdo mahsulot, kategoriya yoki ishlab chiqaruvchi boʻyicha; mijoz filtri.",
    href: "/reports/products",
    anyOf: REPORT_KEYS,
  },
  {
    key: "returns",
    group: "sales",
    icon: Undo2,
    title: "Qaytarishlar",
    description: "QM hujjatlari sabab, mijoz, mahsulot yoki kun boʻyicha; qaytarish ulushi.",
    href: "/reports/returns",
    anyOf: ["reports.all", "reports.view", "reports.own"],
  },
  {
    key: "expenses",
    group: "sales",
    icon: Wallet,
    title: "Xarajatlar",
    description: "Oʻtkazilgan kassa va bank chiqimlari modda, filial, oy yoki kun boʻyicha; Naqd / Bank / Terminal.",
    href: "/reports/expenses",
    anyOf: REPORT_KEYS,
  },
  {
    key: "branch-sales",
    group: "group",
    icon: ArrowLeftRight,
    title: "Filiallararo savdo",
    description: "FS hujjatlari, filiallar matritsasi va guruh ichidagi qarz.",
    href: "/branch-sales",
    anyOf: ["transfer.view", "transfer.fs"],
  },
  {
    key: "operators",
    group: "staff",
    icon: Users,
    title: "Operatorlar savdosi",
    description: "Buyurtma kiritgan xodimlar: buyurtmalar soni va savdo.",
    href: "/reports/sales?groupBy=OPERATOR",
    anyOf: REPORT_KEYS,
  },
  {
    key: "supplier-staff",
    group: "staff",
    icon: UserCheck,
    title: "Taʼminotchi xodim tovari",
    description: "Kirimdagi «Kim nomiga» boʻyicha: Olib keldi, Sotildi, Qoldi tannarxda; Aktiv / Passiv.",
    href: "/reports/supplier-goods?kind=STAFF",
    anyOf: REPORT_KEYS,
    allOf: ["prices.cost"],
  },
  {
    key: "supplier-company",
    group: "staff",
    icon: Factory,
    title: "Taʼminotchi korxona tovari",
    description: "Yetkazib beruvchi boʻyicha: Olib keldi, Sotildi, Qoldi tannarxda.",
    href: "/reports/supplier-goods?kind=COMPANY",
    anyOf: REPORT_KEYS,
    allOf: ["prices.cost"],
  },
  {
    key: "accountants",
    group: "staff",
    icon: FileCheck2,
    title: "Buxgalter natijasi",
    description: "Yuborilgan fakturalar, oʻrtacha vaqt «Yuklanmoqda → Yuborildi», kechikkanlar va hozirgi navbat.",
    href: "/reports/accountants",
    anyOf: ["invoices.view"],
  },
  {
    key: "pickers",
    group: "other",
    icon: Timer,
    title: "Yigʻuvchilar natijasi",
    description: "Har yigʻuvchi boʻyicha: buyurtma, qator va dona; vaqtida / kechikkan.",
    href: "/reports/pickers",
    anyOf: ["reports.pickers"],
    section: "wh",
  },
  {
    key: "markers",
    group: "other",
    icon: ScanBarcode,
    title: "Markirovkachilar natijasi",
    description: "Har markirovkachi boʻyicha: skanerlangan va olib tashlangan kodlar; vaqtida / kechikkan.",
    href: "/reports/markers",
    anyOf: ["reports.markers"],
    module: "mod_marking",
    section: "wh",
  },
  {
    key: "marking-codes",
    group: "other",
    icon: ScanBarcode,
    title: "Markirovka kodlari",
    description: "Davr, mijoz, mahsulot, egasi (mijoz / zaxira) va holat boʻyicha kodlar; Excel.",
    href: "/reports/marking-codes",
    anyOf: ["marking.view", "zcodes.view", "invoices.view"],
    module: "mod_marking",
    section: "wh",
  },
  {
    key: "customer-debts",
    group: "other",
    icon: HandCoins,
    title: "Mijozlar qarzi",
    description: "Qarz qoldigʻi, muddatlar va toʻlov taqvimi.",
    href: "/debts/customers",
    anyOf: ["cdebt.view"],
    section: "money",
  },
  {
    key: "supplier-debts",
    group: "other",
    icon: ReceiptText,
    title: "Yetkazib beruvchilar qarzi",
    description: "Yetkazib beruvchilarga qarz va toʻlov muddatlari.",
    href: "/debts/suppliers",
    anyOf: ["sdebt.view"],
    section: "money",
  },
  {
    key: "reconciliations",
    group: "other",
    icon: FileCheck2,
    title: "Akt sverka",
    description: "Kontragent bilan hisob-kitobni solishtirish.",
    href: "/reconciliations",
    anyOf: ["recon.view"],
    section: "money",
  },
  {
    key: "expiry",
    group: "other",
    icon: CalendarClock,
    title: "Muddat nazorati",
    description: "Muddati yaqin va oʻtgan partiyalar.",
    href: "/expiry",
    anyOf: ["expiry.view"],
    module: "mod_batch_expiry",
    section: "wh",
  },
  {
    key: "audit",
    group: "other",
    icon: ScrollText,
    title: "Audit jurnali",
    description: "Tizimdagi barcha harakatlar tarixi.",
    href: "/settings/audit",
    anyOf: ["audit.view"],
    section: "admin",
  },
];

export const REPORT_GROUPS: ReportGroup[] = ["sales", "group", "staff", "other"];

/** `modules` — `/api/auth/me` → `modules`; nomaʼlum (undefined) boʻlsa modul cheklovi qoʻllanmaydi. */
export function visibleReports(perms: string[], modules?: string[]): ReportEntry[] {
  return REPORTS.filter(
    (r) =>
      r.anyOf.some((k) => perms.includes(k)) &&
      (r.allOf ?? []).every((k) => perms.includes(k)) &&
      (!r.module || moduleShown({ modules }, r.module)),
  );
}

/** Koʻrinadigan hisobotlar guruhlar boʻyicha (boʻsh guruh tashlanadi). */
export function groupedReports(perms: string[], modules?: string[]): { group: ReportGroup; items: ReportEntry[] }[] {
  const list = visibleReports(perms, modules);
  return REPORT_GROUPS.map((group) => ({ group, items: list.filter((r) => r.group === group) })).filter((g) => g.items.length > 0);
}

export function ReportsCatalog() {
  const me = useMe();
  if (!me.data) return null;
  return (
    <Catalog
      perms={me.data.permissions}
      modules={me.data.modules}
      forbidden={!can(me.data, "reports.all") && !can(me.data, "reports.view") && !can(me.data, "reports.own")}
    />
  );
}

function Catalog({ perms, modules, forbidden }: { perms: string[]; modules?: string[]; forbidden: boolean }) {
  const t = useTranslations("reports.catalog");
  const prefs = useReportPrefs();
  const favorites = prefs.data?.favorites ?? [];
  const groups = groupedReports(perms, modules);
  const favs = favoriteEntries(visibleReports(perms, modules), favorites);
  if (forbidden && groups.length === 0) return <ForbiddenState description={t("forbidden")} />;
  return (
    <div className="flex flex-col gap-6">
      <div>
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="mt-1 text-caption text-text-secondary">{t("subtitle")}</p>
      </div>
      <MyReports
        allowed={(href) => groups.some((g) => g.items.some((r) => r.href !== null && href.split("?")[0] === r.href.split("?")[0]))}
      />
      {favs.length > 0 ? (
        <section className="flex flex-col gap-3" aria-labelledby="reports-group-favorites">
          <h2 id="reports-group-favorites" className="flex items-center gap-1.5 text-subtitle">
            <Star size={18} strokeWidth={1.5} className="fill-current text-warning" aria-hidden />
            {t("favorites")}
          </h2>
          <ul className="grid grid-cols-[repeat(auto-fill,minmax(280px,1fr))] gap-4">
            {favs.map((r) => (
              <li key={r.key}>
                <ReportCard entry={r} favorite />
              </li>
            ))}
          </ul>
        </section>
      ) : null}
      {groups.length === 0 ? (
        <EmptyState icon={ChartColumn} title={t("emptyTitle")} description={t("emptyDescription")} />
      ) : (
        groups.map((g) => (
          <section key={g.group} className="flex flex-col gap-3" aria-labelledby={`reports-group-${g.group}`}>
            <h2 id={`reports-group-${g.group}`} className="text-subtitle">
              {t(`groups.${g.group}`)}
            </h2>
            <ul className="grid grid-cols-[repeat(auto-fill,minmax(280px,1fr))] gap-4">
              {g.items.map((r) => (
                <li key={r.key}>
                  <ReportCard entry={r} favorite={favorites.includes(r.key)} />
                </li>
              ))}
            </ul>
          </section>
        ))
      )}
    </div>
  );
}

function ReportCard({ entry: r, favorite }: { entry: ReportEntry; favorite: boolean }) {
  const t = useTranslations("reports.catalog");
  const toggle = useToggleFavorite();
  const Icon = r.icon;
  const title = t(`items.${r.key}.title`);
  const body = (
    <>
      <span className="flex size-9 flex-none items-center justify-center rounded-lg bg-primary-soft text-primary">
        <Icon size={20} strokeWidth={1.5} aria-hidden />
      </span>
      <span className={`flex min-w-0 flex-1 flex-col gap-1 ${r.cost ? "pr-[104px]" : "pr-8"}`}>
        <span className="text-body font-semibold">{title}</span>
        <span className="text-caption text-text-secondary">{t(`items.${r.key}.description`)}</span>
      </span>
      {r.cost && (
        <span className="absolute top-3 right-12 flex h-[22px] items-center gap-1 rounded-md bg-background px-2 text-caption font-medium text-text-secondary">
          <Lock size={12} strokeWidth={1.5} aria-hidden /> {t("costTag")}
        </span>
      )}
      {r.section && <span className="absolute right-3 bottom-3 text-caption text-primary">{t(`sections.${r.section}`)} →</span>}
    </>
  );
  const cls = "relative flex h-full min-h-24 items-start gap-3 rounded-[10px] border border-border bg-surface p-4 text-left";
  return (
    <div className="relative h-full">
      {r.href ? (
        <Link href={r.href} className={`${cls} hover:bg-background`}>
          {body}
        </Link>
      ) : (
        <div className={cls}>{body}</div>
      )}
      <button
        type="button"
        aria-pressed={favorite}
        aria-label={favorite ? t("favoriteRemove", { name: title }) : t("favoriteAdd", { name: title })}
        title={favorite ? t("favoriteRemove", { name: title }) : t("favoriteAdd", { name: title })}
        disabled={toggle.isPending}
        onClick={() =>
          toggle.mutate({ reportKey: r.key, favorite: !favorite }, { onError: (e) => toast({ tone: "danger", title: e.message }) })
        }
        className={`absolute top-2 right-2 flex size-9 items-center justify-center rounded-md hover:bg-background ${favorite ? "text-warning" : "text-text-disabled hover:text-text-secondary"}`}
      >
        <Star size={18} strokeWidth={1.5} className={favorite ? "fill-current" : undefined} aria-hidden />
      </button>
    </div>
  );
}
