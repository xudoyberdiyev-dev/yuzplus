import {
  MessagesSquare,
  Archive,
  Armchair,
  ArrowLeftRight,
  Banknote,
  Boxes,
  Building,
  Building2,
  Calculator,
  CalendarClock,
  ChartColumn,
  ChartLine,
  ClipboardCheck,
  ClipboardList,
  Database,
  Eye,
  Factory,
  FileBadge,
  FileCheck2,
  FileText,
  HandCoins,
  House,
  LayoutGrid,
  Landmark,
  List,
  MapPinned,
  MonitorDot,
  PackageCheck,
  PackageMinus,
  PackagePlus,
  PackageSearch,
  PhoneCall,
  Pill,
  ReceiptText,
  Scale,
  ScanLine,
  ScrollText,
  Settings,
  ShieldCheck,
  Stamp,
  Tags,
  Target,
  Tag,
  Thermometer,
  TrendingUp,
  Truck,
  Users,
  UsersRound,
  Wallet,
  type LucideIcon,
} from "lucide-react";
import type { ModuleKey } from "@/features/auth/use-feature";
import type navGroups from "@/messages/uz-Latn/navGroups.json";
import type nav from "@/messages/uz-Latn/nav.json";

export type NavKey = keyof typeof nav;
export type NavGroupKey = keyof typeof navGroups;

export interface NavItem {
  /** Lugʻat kaliti ham (`nav.<key>`); `label` — uz-Latn matni (lugʻat bilan bir xil, testda tekshiriladi). */
  key: NavKey;
  label: string;
  href: string;
  icon: LucideIcon;
  /** Koʻrish uchun ruxsat kalitlaridan biri kerak (1.3, T12 §7 «Menyu sahifalari»); berilmasa — hamma. */
  anyOf?: string[];
  /** Shu manzillar (va ichki sahifalari) bu bandga tegishli emas — boshqa band faol boʻladi. */
  not?: string[];
  /** Shu band ostidagi boshqa sahifalar (yorliqlar): ularda ham band faol koʻrinadi. */
  also?: string[];
  /** Panel bandi — faqat bosh sahifasi shu panel boʻlgan rolga koʻrinadi (prototip: Monitor/Yigʻish/Markirovka/Reysim — oʻz rollari uchun). */
  panel?: string | readonly string[];
  /** Yorliqli band: manzil — foydalanuvchiga ruxsatli birinchi yorliq (masalan, Xarid uchun «Qaytarish» → YB ga qaytarish). */
  hub?: HubKey;
  /** Faqat aynan shu manzilda faol (ichki sahifalarning oʻz bandi bor — masalan, Sozlamalar va Boshqaruv bandlari). */
  exact?: boolean;
  /** KS1-2: band shu kompaniya moduliga tegishli — modul oʻchiq boʻlsa koʻrinmaydi. */
  module?: ModuleKey;
}

export interface NavGroup {
  /** Lugʻat kaliti (`navGroups.<key>`); sarlavhasiz guruhda yoʻq. */
  key?: NavGroupKey;
  title?: string;
  items: NavItem[];
}

export type HubTabKey =
  | "transfersAll"
  | "transfersWarehouse"
  | "transfersZone"
  | "transfersBranch"
  | "returnsCustomer"
  | "returnsWriteOffs"
  | "returnsSupplier"
  | "supplierDebtsDebts"
  | "supplierDebtsBonus"
  | "monitoringWarehouse"
  | "monitoringPanels"
  | "shipmentsList"
  | "shipmentsLabels"
  | "receiptsList"
  | "receiptsExpected"
  | "cashBankCash"
  | "cashBankBank"
  | "cashBankPayments"
  | "debtsCustomers"
  | "debtsSuppliers"
  | "debtsRecon"
  | "debtsCustody"
  | "debtsMoneyAlerts"
  | "pricesList"
  | "pricesReference"
  | "pricesZones"
  | "staffEmployees"
  | "staffRoles"
  | "settingsMain"
  | "settingsLaunch"
  | "settingsCompany"
  | "settingsBranches"
  | "settingsWarehouses"
  | "settingsAudit"
  | "settingsIntegrations"
  | "settingsAssistant";

export interface HubTab {
  key: HubTabKey;
  href: string;
  anyOf: string[];
  /** Faqat aynan shu manzilda faol. */
  exact?: boolean;
  /** Shu yorliqqa tegishli boshqa sahifalar (va ularning ichki sahifalari). */
  also?: string[];
  /** Kompaniya kaliti(lari) (`/api/auth/me` → `features`): hammasi yoqilgan boʻlsagina yorliq koʻrinadi. */
  features?: string[];
}

/** Koʻchirishning istalgan turini koʻrish ruxsatlari. */
export const TRANSFER_ANY = [
  "transfer.view",
  "transfer.zk",
  "transfer.quar",
  "transfer.ok",
  "transfer.fs",
  "transfer.send",
  "transfer.receive",
] as const;

/** UI-2 «Ishga tushirish» roʻyxatini koʻrish: qadamlardan birini koʻra oladigan har kim. */
export const LAUNCH_ANY = [
  "settings.view",
  "company.view",
  "branches.view",
  "warehouses.view",
  "staff.view",
  "opening.list",
  "opening.view",
  "zcodes.view",
  "migration.run",
] as const;

/** Bitta menyu bandi ostidagi sahifalar (prototip: «Koʻchirish», «Qaytarish va hisobdan chiqarish», YB qarzi → Bonus balans). */
export const HUBS = {
  transfers: [
    { key: "transfersAll", href: "/transfers", anyOf: [...TRANSFER_ANY] },
    {
      key: "transfersWarehouse",
      href: "/warehouse-transfers",
      anyOf: ["transfer.view", "transfer.ok", "transfer.send", "transfer.receive"],
    },
    { key: "transfersZone", href: "/zone-transfers", anyOf: ["transfer.view", "transfer.zk", "transfer.quar"] },
    { key: "transfersBranch", href: "/branch-sales", anyOf: ["transfer.view", "transfer.fs", "transfer.send", "transfer.receive"] },
  ],
  returns: [
    { key: "returnsCustomer", href: "/customer-returns", anyOf: ["qm.view", "qm.create", "qm.approve"] },
    { key: "returnsWriteOffs", href: "/write-offs", anyOf: ["hc.view", "hc.create", "hc.approve"] },
    { key: "returnsSupplier", href: "/supplier-returns", anyOf: ["qy.view", "qy.create", "qy.approve"] },
  ],
  supplierDebts: [
    { key: "supplierDebtsDebts", href: "/debts/suppliers", anyOf: ["sdebt.view"] },
    { key: "supplierDebtsBonus", href: "/bonuses", anyOf: ["sdebt.view", "supplierBonus.confirm"] },
  ],
  // UI-1 (egasi 16.12 / 19.12.2026, «Yangi imkoniyatlar» kaliti): birlashgan menyu bandlari — sahifa tepasida boʻlim yorliqlari
  monitoring: [
    { key: "monitoringWarehouse", href: "/warehouse", anyOf: ["orders.queue"] },
    { key: "monitoringPanels", href: "/panel-monitor", anyOf: ["panels.monitor"] },
  ],
  shipments: [
    { key: "shipmentsList", href: "/shipments", anyOf: ["shipments.view"] },
    { key: "shipmentsLabels", href: "/box-labels", anyOf: ["labels.print"] },
  ],
  receipts: [
    { key: "receiptsList", href: "/receipts", anyOf: ["receipt.view"] },
    { key: "receiptsExpected", href: "/expected-receipts", anyOf: ["kk.view", "kk.create", "kk.approve"] },
  ],
  cashBank: [
    { key: "cashBankCash", href: "/cash", anyOf: ["cash.view"] },
    { key: "cashBankBank", href: "/bank", anyOf: ["bank.view"] },
    { key: "cashBankPayments", href: "/payments", anyOf: ["payments.view"] },
  ],
  debts: [
    { key: "debtsCustomers", href: "/debts/customers", anyOf: ["cdebt.view"] },
    { key: "debtsSuppliers", href: "/debts/suppliers", also: ["/bonuses"], anyOf: ["sdebt.view", "supplierBonus.confirm"] },
    { key: "debtsRecon", href: "/reconciliations", anyOf: ["recon.view"] },
    // V2-M4-5: pul va qaytgan tovar kimning qoʻlida (Javobgarlik paneli; hub faqat «Yangi imkoniyatlar» menyusida)
    { key: "debtsCustody", href: "/custody", anyOf: ["shortage.view", "approvals.director"] },
    // AI2-2: qarz va pul ogohlantirishlari — faqat Direktor va Bosh administrator («Yangi imkoniyatlar» menyusida)
    { key: "debtsMoneyAlerts", href: "/money-alerts", anyOf: ["alerts.money"] },
  ],
  prices: [
    { key: "pricesList", href: "/prices", anyOf: ["prices.view"] },
    { key: "pricesReference", href: "/reference-prices", anyOf: ["prices.reference"] },
    { key: "pricesZones", href: "/sales-zones", anyOf: ["salesZones.view", "salesZones.edit"] },
  ],
  staff: [
    { key: "staffEmployees", href: "/settings/employees", anyOf: ["staff.view"] },
    { key: "staffRoles", href: "/settings/roles", anyOf: ["roles.view"] },
  ],
  settings: [
    { key: "settingsMain", href: "/settings", exact: true, anyOf: ["settings.view"] },
    {
      key: "settingsLaunch",
      href: "/settings/launch",
      also: ["/opening", "/reserve-codes", "/settings/migration"],
      anyOf: [...LAUNCH_ANY],
    },
    { key: "settingsCompany", href: "/company", anyOf: ["company.view", "company.edit"] },
    { key: "settingsBranches", href: "/settings/branches", anyOf: ["branches.view"] },
    { key: "settingsWarehouses", href: "/settings/warehouses", anyOf: ["warehouses.view"] },
    { key: "settingsAudit", href: "/settings/audit", anyOf: ["audit.view"] },
    // INT-0: faqat «Yangi imkoniyatlar» menyusidagi boʻlim yorligʻi (eski menyuda yoʻq)
    { key: "settingsIntegrations", href: "/settings/integrations", anyOf: ["integrations.manage"] },
    // YAI 2-qism: «Xodimlar savollari» — faqat «AI yordamchi» kaliti yoqilgan boʻlsa (egasi/Direktor)
    {
      key: "settingsAssistant",
      href: "/settings/assistant",
      anyOf: ["settings.edit"],
      features: ["new_features", "ai_assistant"],
    },
  ],
} satisfies Record<string, HubTab[]>;

export type HubKey = keyof typeof HUBS;

/** Yorliq faolmi: oʻz manzili (yoki `also` sahifalari) va ularning ichki sahifalari. */
export function isTabActive(pathname: string, tab: Pick<HubTab, "href" | "exact" | "also">): boolean {
  const hit = (href: string) => pathname === href || pathname.startsWith(`${href}/`);
  return tab.exact ? pathname === tab.href || (tab.also ?? []).some(hit) : hit(tab.href) || (tab.also ?? []).some(hit);
}

/** Yorliqli bandning barcha sahifalari (menyuda band faol boʻlishi uchun). */
const hubPages = (hub: HubKey): string[] => (HUBS[hub] as HubTab[]).flatMap((t) => [t.href, ...(t.also ?? [])]);
/** Yorliqli bandni koʻrish: yorliqlardan birining ruxsati yetarli. */
const hubAny = (hub: HubKey): string[] => [...new Set((HUBS[hub] as HubTab[]).flatMap((t) => t.anyOf))];

/** Ruxsat boʻyicha koʻrinadigan yorliqlar (bittasi qolsa — yorliq qatori koʻrsatilmaydi). */
export function hubTabsFor(hub: HubKey, permissions: string[] | undefined, features?: string[]): HubTab[] {
  if (!permissions) return [];
  return (HUBS[hub] as HubTab[]).filter(
    (t) => t.anyOf.some((k) => permissions.includes(k)) && (t.features ?? []).every((f) => features?.includes(f) ?? false),
  );
}

/** Koʻchirishning uch turi — bitta «Koʻchirish» bandi, sahifalarda yorliqlar. */
export const TRANSFER_PAGES = ["/transfers", "/warehouse-transfers", "/zone-transfers", "/branch-sales"] as const;
/** «Qaytarish va hisobdan chiqarish» yorliqlari. */
export const RETURN_PAGES = ["/customer-returns", "/write-offs", "/supplier-returns"] as const;

/** Menyu tuzilmasi — prototip `100plus ERP` (NAV) bilan aynan. */
export const navigation: NavGroup[] = [
  {
    items: [
      { key: "home", label: "Bosh sahifa", href: "/", icon: House },
      // O12: ichki xabarlar va topshiriqlar — barcha rollar (panel rollari ham)
      { key: "messages", label: "Xabarlar", href: "/messages", icon: MessagesSquare, anyOf: ["messages.use"] },
    ],
  },
  {
    // Panel rollari (Ombor mudiri, Yigʻuvchi, Markirovkachi, Haydovchi) — faqat oʻz paneli
    items: [
      // Q12-2 (egasi 12.12.2026): Ombor monitori — Filial rahbariga ham
      { key: "warehouse", label: "Monitor", href: "/warehouse", icon: MonitorDot, anyOf: ["orders.queue"], panel: ["keeper", "branch"] },
      { key: "picking", label: "Yigʻish", href: "/picking", icon: ClipboardCheck, anyOf: ["picking.do"], panel: "picker" },
      {
        key: "marking",
        label: "Markirovka",
        href: "/marking",
        icon: ScanLine,
        anyOf: ["marking.scan"],
        panel: "marker",
        module: "mod_marking",
      },
      { key: "driver", label: "Reysim", href: "/driver", icon: Truck, anyOf: ["trip.driver"], panel: "driver" },
      // V1Y-3 (K3): rahbarga panellar kuzatuvi (faqat koʻrish) — Direktor, Bosh admin, Filial rahbari
      { key: "panelMonitor", label: "Panellar kuzatuvi", href: "/panel-monitor", icon: Eye, anyOf: ["panels.monitor"] },
    ],
  },
  {
    key: "sales",
    title: "Savdo",
    items: [
      {
        key: "orders",
        label: "Buyurtmalar",
        href: "/orders",
        icon: ClipboardList,
        anyOf: ["orders.create", "orders.manage", "orders.queue"],
      },
      {
        key: "approvals",
        label: "Tasdiqlash",
        href: "/approvals",
        icon: Stamp,
        anyOf: ["approvals.view", "approvals.branch", "approvals.director"],
      },
      { key: "shipments", label: "Joʻnatish", href: "/shipments", icon: PackageCheck, anyOf: ["shipments.view"] },
      // ET (egasi 01.12.2026): quti etiketkalari — Ombor mudiri
      { key: "boxLabels", label: "Quti etiketkalari", href: "/box-labels", icon: Tags, anyOf: ["labels.print"] },
    ],
  },
  {
    key: "warehouse",
    title: "Ombor",
    items: [
      { key: "receipts", label: "Kirim", href: "/receipts", icon: PackagePlus, anyOf: ["receipt.view"] },
      {
        key: "expectedReceipts",
        label: "Kutilayotgan kirim",
        href: "/expected-receipts",
        icon: PackageSearch,
        anyOf: ["kk.view", "kk.create", "kk.approve"],
      },
      // T8-4 (egasi 08.12.2026): Oʻrtacha sotuv va buyurtma tavsiyasi — Xarid, Direktor, Bosh admin, Filial rahbari
      { key: "avgSales", label: "Oʻrtacha sotuv", href: "/avg-sales", icon: TrendingUp, anyOf: ["avgsales.view"] },
      { key: "stock", label: "Qoldiqlar", href: "/stock", icon: Boxes, anyOf: ["stock.view"] },
      { key: "expiry", label: "Muddat nazorati", href: "/expiry", icon: CalendarClock, anyOf: ["expiry.view"], module: "mod_batch_expiry" },
      {
        key: "transfers",
        label: "Koʻchirish",
        href: TRANSFER_PAGES[0],
        also: [...TRANSFER_PAGES],
        hub: "transfers",
        icon: ArrowLeftRight,
        anyOf: [...TRANSFER_ANY],
      },
      {
        key: "inventory-counts",
        label: "Inventarizatsiya",
        href: "/inventory-counts",
        icon: ClipboardCheck,
        anyOf: ["inventory.view", "inventory.create", "inventory.count", "inventory.approve"],
      },
      {
        key: "returns",
        label: "Qaytarish va hisobdan chiqarish",
        href: RETURN_PAGES[0],
        also: [...RETURN_PAGES],
        hub: "returns",
        icon: PackageMinus,
        anyOf: ["qm.view", "qm.create", "qm.approve", "hc.view", "hc.create", "hc.approve", "qy.view", "qy.create", "qy.approve"],
      },
      { key: "reserveCodes", label: "Zaxira kodlar", href: "/reserve-codes", icon: Archive, anyOf: ["zcodes.view"] },
      { key: "opening", label: "Boshlangʻich qoldiq", href: "/opening", icon: Database, anyOf: ["opening.list", "opening.view"] },
    ],
  },
  {
    key: "money",
    title: "Pul",
    items: [
      { key: "payments", label: "Toʻlovlar", href: "/payments", icon: Wallet, anyOf: ["payments.view"] },
      { key: "cash", label: "Kassa", href: "/cash", icon: Banknote, anyOf: ["cash.view"] },
      { key: "bank", label: "Bank", href: "/bank", icon: Landmark, anyOf: ["bank.view"] },
      { key: "invoices", label: "Fakturalar", href: "/invoices", icon: FileText, anyOf: ["invoices.view"] },
      { key: "customer-debts", label: "Mijozlar qarzi", href: "/debts/customers", icon: HandCoins, anyOf: ["cdebt.view"] },
      {
        key: "supplier-debts",
        label: "Yetkazib beruvchilar qarzi",
        href: "/debts/suppliers",
        also: ["/bonuses"],
        hub: "supplierDebts",
        icon: ReceiptText,
        anyOf: ["sdebt.view", "supplierBonus.confirm"],
      },
      { key: "reconciliations", label: "Akt sverka", href: "/reconciliations", icon: FileCheck2, anyOf: ["recon.view"] },
    ],
  },
  {
    key: "references",
    title: "Maʼlumotnomalar",
    items: [
      { key: "products", label: "Mahsulotlar", href: "/products", icon: Pill, anyOf: ["products.view"] },
      { key: "customers", label: "Mijozlar", href: "/customers", icon: Users, anyOf: ["clients.view"] },
      { key: "suppliers", label: "Yetkazib beruvchilar", href: "/suppliers", icon: Factory, anyOf: ["suppliers.view"] },
      { key: "prices", label: "Narxlar", href: "/prices", icon: Tag, anyOf: ["prices.view"] },
      { key: "referencePrices", label: "Referent narxlar", href: "/reference-prices", icon: Scale, anyOf: ["prices.reference"] },
      { key: "salesZones", label: "Savdo zonalari", href: "/sales-zones", icon: MapPinned, anyOf: ["salesZones.view", "salesZones.edit"] },
      { key: "dictionaries", label: "Boshqa maʼlumotnomalar", href: "/dictionaries", icon: List, anyOf: ["lookups.view"] },
    ],
  },
  {
    // Prototip: «Hisobotlar» — sarlavhasiz, yuqori darajadagi band
    items: [
      {
        key: "directorAnalytics",
        label: "Direktor analitikasi",
        href: "/reports/director",
        icon: ChartLine,
        anyOf: ["reports.all", "reports.view"],
      },
      {
        key: "reports",
        label: "Hisobotlar",
        href: "/reports",
        not: ["/reports/director"],
        icon: ChartColumn,
        anyOf: ["reports.view", "reports.own", "reports.pickers", "reports.markers"],
      },
      { key: "kpi", label: "Operatorlar KPI", href: "/kpi", icon: Target, anyOf: ["kpi.view", "kpi.plan"] },
    ],
  },
  {
    key: "admin",
    title: "Boshqaruv",
    items: [
      { key: "company", label: "Kompaniya", href: "/company", icon: Building, anyOf: ["company.view", "company.edit"] },
      { key: "branches", label: "Filiallar", href: "/settings/branches", icon: Building2, anyOf: ["branches.view"] },
      { key: "warehouses", label: "Omborlar va zonalar", href: "/settings/warehouses", icon: LayoutGrid, anyOf: ["warehouses.view"] },
      { key: "staff", label: "Xodimlar", href: "/settings/employees", icon: UsersRound, anyOf: ["staff.view"] },
      { key: "roles", label: "Rollar va ruxsatlar", href: "/settings/roles", icon: ShieldCheck, anyOf: ["roles.view"] },
      { key: "audit", label: "Audit jurnali", href: "/settings/audit", icon: ScrollText, anyOf: ["audit.view"] },
      {
        key: "settings",
        label: "Sozlamalar",
        href: "/settings",
        exact: true,
        icon: Settings,
        anyOf: ["settings.view"],
      },
    ],
  },
];

/**
 * UI-1 (egasi 16.12.2026, «boshla» 19.12.2026 11:19): soddalashtirilgan menyu — `design/ui-soddalashtirish/ui-1-direktor-menyu.png`.
 * Faqat «Yangi imkoniyatlar» kaliti yoqilganda. Hech bir sahifa oʻchmaydi: marshrut va ruxsatlar oʻsha, birlashgan bandlar
 * sahifa tepasida yorliqlar bilan (`HUBS`); Boshlangʻich qoldiq, Zaxira kodlar — Sozlamalar → «Ishga tushirish» (UI-2).
 */
export const navigationV2: NavGroup[] = [
  {
    // Sarlavhasiz — doim ochiq (yigʻilmaydi)
    items: [
      { key: "home", label: "Bosh sahifa", href: "/", icon: House },
      { key: "messages", label: "Xabarlar", href: "/messages", icon: MessagesSquare, anyOf: ["messages.use"] },
      // Rahbarga: Monitor + Panellar kuzatuvi (Ombor mudirida Monitor — oʻz paneli sifatida qoladi)
      {
        key: "monitoring",
        label: "Kuzatuv",
        href: "/panel-monitor",
        also: hubPages("monitoring"),
        hub: "monitoring",
        icon: Eye,
        anyOf: ["panels.monitor"],
      },
    ],
  },
  {
    items: [
      { key: "warehouse", label: "Monitor", href: "/warehouse", icon: MonitorDot, anyOf: ["orders.queue"], panel: "keeper" },
      { key: "picking", label: "Yigʻish", href: "/picking", icon: ClipboardCheck, anyOf: ["picking.do"], panel: "picker" },
      {
        key: "marking",
        label: "Markirovka",
        href: "/marking",
        icon: ScanLine,
        anyOf: ["marking.scan"],
        panel: "marker",
        module: "mod_marking",
      },
      { key: "driver", label: "Reysim", href: "/driver", icon: Truck, anyOf: ["trip.driver"], panel: "driver" },
    ],
  },
  {
    key: "sales",
    title: "Savdo",
    items: [
      {
        key: "orders",
        label: "Buyurtmalar",
        href: "/orders",
        icon: ClipboardList,
        anyOf: ["orders.create", "orders.manage", "orders.queue"],
      },
      {
        key: "approvals",
        label: "Tasdiqlash",
        href: "/approvals",
        icon: Stamp,
        anyOf: ["approvals.view", "approvals.branch", "approvals.director"],
      },
      // TK-1 (egasi 21.12.2026): «bu hafta olmagan» mijozlar — operatorga qoʻngʻiroq roʻyxati (faqat «Yangi imkoniyatlar»)
      { key: "lapsed", label: "Qoʻngʻiroq roʻyxati", href: "/lapsed-customers", icon: PhoneCall, anyOf: ["clients.lapsed"] },
      {
        key: "shipments",
        label: "Joʻnatish",
        href: "/shipments",
        also: hubPages("shipments"),
        hub: "shipments",
        icon: PackageCheck,
        anyOf: hubAny("shipments"),
      },
    ],
  },
  {
    key: "warehouse",
    title: "Ombor",
    items: [
      {
        key: "receipts",
        label: "Kirim",
        href: "/receipts",
        also: hubPages("receipts"),
        hub: "receipts",
        icon: PackagePlus,
        anyOf: hubAny("receipts"),
      },
      { key: "stock", label: "Qoldiqlar", href: "/stock", icon: Boxes, anyOf: ["stock.view"] },
      { key: "expiry", label: "Muddat nazorati", href: "/expiry", icon: CalendarClock, anyOf: ["expiry.view"], module: "mod_batch_expiry" },
      // SERT (egasi 27.12.2026): dori partiyalarining sertifikatlari — faqat farmatsevtika va «Yangi imkoniyatlar»
      { key: "certificates", label: "Sertifikatlar", href: "/certificates", icon: FileBadge, anyOf: ["stock.view"], module: "mod_pharma" },
      // TK-5 (egasi 21.12.2026): harorat jurnali (GDP) — sovutkich va xonalar, kuniga 2 marta (faqat «Yangi imkoniyatlar»)
      { key: "temperature", label: "Harorat jurnali", href: "/temperature", icon: Thermometer, anyOf: ["temp.log", "temp.manage"] },
      {
        key: "transfers",
        label: "Koʻchirish",
        href: TRANSFER_PAGES[0],
        also: [...TRANSFER_PAGES],
        hub: "transfers",
        icon: ArrowLeftRight,
        anyOf: [...TRANSFER_ANY],
      },
      {
        key: "inventory-counts",
        label: "Inventarizatsiya",
        href: "/inventory-counts",
        icon: ClipboardCheck,
        anyOf: ["inventory.view", "inventory.create", "inventory.count", "inventory.approve"],
      },
      {
        key: "returns",
        label: "Qaytarish va hisobdan chiqarish",
        href: RETURN_PAGES[0],
        also: [...RETURN_PAGES],
        hub: "returns",
        icon: PackageMinus,
        anyOf: hubAny("returns"),
      },
    ],
  },
  {
    key: "money",
    title: "Pul",
    items: [
      {
        key: "cashBank",
        label: "Kassa va bank",
        href: "/cash",
        also: hubPages("cashBank"),
        hub: "cashBank",
        icon: Banknote,
        anyOf: hubAny("cashBank"),
      },
      { key: "invoices", label: "Fakturalar", href: "/invoices", icon: FileText, anyOf: ["invoices.view"] },
      // V2-M3 (egasi 23.12.2026): oy boʻyicha kirim, sotuv va fakturalar yigʻmasi — faqat oʻqish (faqat «Yangi imkoniyatlar»)
      { key: "accounting", label: "Buxgalteriya", href: "/accounting", icon: Calculator, anyOf: ["invoices.view"] },
      {
        key: "debts",
        label: "Qarzlar",
        href: "/debts/customers",
        also: hubPages("debts"),
        hub: "debts",
        icon: HandCoins,
        anyOf: hubAny("debts"),
      },
    ],
  },
  {
    key: "references",
    title: "Maʼlumotnomalar",
    items: [
      { key: "products", label: "Mahsulotlar", href: "/products", icon: Pill, anyOf: ["products.view"] },
      { key: "customers", label: "Mijozlar", href: "/customers", icon: Users, anyOf: ["clients.view"] },
      { key: "suppliers", label: "Yetkazib beruvchilar", href: "/suppliers", icon: Factory, anyOf: ["suppliers.view"] },
      { key: "prices", label: "Narxlar", href: "/prices", also: hubPages("prices"), hub: "prices", icon: Tag, anyOf: hubAny("prices") },
      { key: "dictionaries", label: "Boshqa maʼlumotnomalar", href: "/dictionaries", icon: List, anyOf: ["lookups.view"] },
      // V2-M1 (egasi 23.12.2026): korxona mol-mulki — kimda va qayerda (faqat «Yangi imkoniyatlar»)
      { key: "assets", label: "Inventar", href: "/assets", icon: Armchair, anyOf: ["assets.view", "assets.manage"] },
    ],
  },
  {
    key: "analysis",
    title: "Tahlil",
    items: [
      {
        key: "directorAnalytics",
        label: "Direktor analitikasi",
        href: "/reports/director",
        icon: ChartLine,
        anyOf: ["reports.all", "reports.view"],
      },
      {
        key: "reports",
        label: "Hisobotlar",
        href: "/reports",
        not: ["/reports/director"],
        icon: ChartColumn,
        anyOf: ["reports.view", "reports.own", "reports.pickers", "reports.markers"],
      },
      { key: "avgSales", label: "Oʻrtacha sotuv", href: "/avg-sales", icon: TrendingUp, anyOf: ["avgsales.view"] },
      { key: "kpi", label: "Operatorlar KPI", href: "/kpi", icon: Target, anyOf: ["kpi.view", "kpi.plan"] },
    ],
  },
  {
    key: "admin",
    title: "Boshqaruv",
    items: [
      {
        key: "staffRoles",
        label: "Xodimlar va rollar",
        href: "/settings/employees",
        also: hubPages("staff"),
        hub: "staff",
        icon: UsersRound,
        anyOf: hubAny("staff"),
      },
      {
        key: "settings",
        label: "Sozlamalar",
        href: "/settings",
        also: hubPages("settings"),
        not: hubPages("staff"),
        hub: "settings",
        icon: Settings,
        anyOf: hubAny("settings"),
      },
    ],
  },
];

/** Band faolmi: oʻz manzili yoki `also` sahifalaridan biri (va ularning ichki sahifalari). */
export function isNavActive(pathname: string, item: Pick<NavItem, "href" | "also" | "exact" | "not">): boolean {
  if (item.exact) return pathname === item.href;
  const hit = (href: string) => (href === "/" ? pathname === "/" : pathname === href || pathname.startsWith(`${href}/`));
  if ((item.not ?? []).some(hit)) return false;
  return hit(item.href) || (item.also ?? []).some(hit);
}

/** Ruxsatga qarab menyu (`home` — rolning bosh sahifasi; berilmasa panel bandlari ham qoladi — buyruqlar oynasi uchun): frontend faqat koʻrinishni boshqaradi, yakuniy ruxsat serverda. */
const panelOf = (i: NavItem): readonly string[] => (typeof i.panel === "string" ? [i.panel] : (i.panel ?? []));

/** KS1-2: `modules` — yoqilgan kompaniya modullari (`/api/auth/me` → `modules`); berilmasa modul boʻyicha filtr yoʻq. */
export function moduleVisible(item: Pick<NavItem, "module">, modules: string[] | undefined): boolean {
  return !item.module || modules === undefined || modules.includes(item.module);
}

export function navigationFor(permissions: string[] | undefined, home?: string, v2 = false, modules?: string[]): NavGroup[] {
  if (!permissions) return [];
  return (v2 ? navigationV2 : navigation)
    .map((g) => ({
      ...g,
      items: g.items
        .filter(
          (i) =>
            (!i.panel || home === undefined || panelOf(i).includes(home)) &&
            (!i.anyOf || i.anyOf.some((k) => permissions.includes(k))) &&
            moduleVisible(i, modules),
        )
        .map((i) => (i.hub ? { ...i, href: hubTabsFor(i.hub, permissions)[0]?.href ?? i.href } : i)),
    }))
    .filter((g) => g.items.length > 0);
}
