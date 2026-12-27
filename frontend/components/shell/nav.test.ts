import { describe, expect, it } from "vitest";
import { HUBS, hubTabsFor, isNavActive, isTabActive, navigation, navigationFor, navigationV2 } from "./nav";

const keys = (perms: string[], home?: string) => navigationFor(perms, home).flatMap((g) => g.items.map((i) => i.key));

describe("ruxsatga qarab menyu", () => {
  it("EQ2/OP1: Operator (V124, V129 dan keyingi ruxsatlar) — referent narx, HC/QY, yetkazib beruvchilar, hisobotlar, maʼlumotnomalar yoʻq; mijoz qaytarishi bor", () => {
    const operator = [
      "clients.contact",
      "clients.create",
      "clients.lic",
      "clients.view",
      "invoices.edit",
      "kk.view",
      "messages.use",
      "orders.cancel",
      "orders.create",
      "orders.discount",
      "orders.view",
      "payments.noncash",
      "prices.view",
      "products.view",
      "qm.create",
      "qm.view",
      "salesZones.view",
      "shipments.view",
      "stock.view",
    ];
    const k = keys(operator, "operator");
    expect(k).toEqual(expect.arrayContaining(["orders", "customers", "products", "prices"]));
    // OP1 (V129): «Boshqa maʼlumotnomalar» ham yoʻq
    for (const gone of ["referencePrices", "suppliers", "reports", "dictionaries"]) expect(k).not.toContain(gone);
    expect(hubTabsFor("returns", operator).map((t) => t.href)).toEqual(["/customer-returns"]);
  });

  it("panel rollari (masalan, haydovchi) faqat bosh sahifa va oʻz panelini koʻradi", () => {
    expect(keys(["trip.driver"], "driver")).toEqual(["home", "driver"]);
    expect(keys(["orders.view", "picking.do"], "picker")).toEqual(["home", "picking"]);
    expect(keys(["marking.scan", "marking.view"], "marker")).toEqual(["home", "marking"]);
  });

  it("panel bandlari boshqa rollarga koʻrinmaydi (Direktorda Monitor yoʻq), buyruqlar oynasida — bor", () => {
    expect(keys(["orders.queue", "orders.manage"], "director")).toEqual(["home", "orders"]);
    expect(keys(["orders.queue"])).toContain("warehouse");
    // V1Y-3 (K3): panellar kuzatuvi — faqat panels.monitor bilan (rahbar)
    expect(keys(["panels.monitor"], "branch")).toEqual(["home", "panelMonitor"]);
    expect(keys(["marking.scan"], "marker")).not.toContain("panelMonitor");
  });

  it("Q12-2: Filial rahbari — Monitor; Yigʻuvchi / Markirovkachi — Buyurtmalarsiz; Operator — Muddat nazorati", () => {
    expect(keys(["orders.queue", "orders.manage", "qy.view"], "branch")).toEqual(
      expect.arrayContaining(["warehouse", "orders", "returns"]),
    );
    expect(keys(["picking.do", "orders.hold"], "picker")).toEqual(["home", "picking"]);
    expect(keys(["marking.scan", "marking.view"], "marker")).not.toContain("orders");
    expect(keys(["orders.create", "expiry.view"], "operator")).toContain("expiry");
    expect(hubTabsFor("returns", ["qy.view", "hc.view"]).map((t) => t.href)).toContain("/supplier-returns");
  });

  it("kalitga qarab: Qoldiqlar — stock.view, Sozlamalar — settings.view", () => {
    expect(keys(["receipt.view", "products.view"], "")).toEqual(["home", "receipts", "products"]);
    expect(keys(["staff.view"], "")).toEqual(["home", "staff"]);
    expect(keys(["settings.view"], "")).toEqual(["home", "settings"]);
    expect(keys(["stock.view"], "")).toContain("stock");
    expect(navigationFor(undefined)).toEqual([]);
    expect(keys(["cdebt.view", "sdebt.view"], "")).toEqual(["home", "customer-debts", "supplier-debts"]);
    expect(keys(["recon.view"], "")).toEqual(["home", "reconciliations"]);
  });

  it("prototip tuzilmasi: guruhlar va bandlar tartibi", () => {
    const groups = navigation.filter((g) => g.key).map((g) => [g.key, g.items.map((i) => i.key)]);
    expect(groups).toEqual([
      ["sales", ["orders", "approvals", "shipments", "boxLabels"]],
      [
        "warehouse",
        [
          "receipts",
          "expectedReceipts",
          "avgSales",
          "stock",
          "expiry",
          "transfers",
          "inventory-counts",
          "returns",
          "reserveCodes",
          "opening",
        ],
      ],
      ["money", ["payments", "cash", "bank", "invoices", "customer-debts", "supplier-debts", "reconciliations"]],
      ["references", ["products", "customers", "suppliers", "prices", "referencePrices", "salesZones", "dictionaries"]],
      ["admin", ["company", "branches", "warehouses", "staff", "roles", "audit", "settings"]],
    ]);
  });

  it("yorliq sahifalarida ham band faol: Koʻchirish, Qaytarish, YB qarzi → Bonus", () => {
    const item = (k: string) => navigation.flatMap((g) => g.items).find((i) => i.key === k)!;
    expect(isNavActive("/zone-transfers/5", item("transfers"))).toBe(true);
    expect(isNavActive("/branch-sales", item("transfers"))).toBe(true);
    expect(isNavActive("/supplier-returns", item("returns"))).toBe(true);
    expect(isNavActive("/customer-returns", item("returns"))).toBe(true);
    expect(isNavActive("/bonuses", item("supplier-debts"))).toBe(true);
    expect(isNavActive("/settings/roles", item("settings"))).toBe(false);
    expect(isNavActive("/settings/roles/3", item("roles"))).toBe(true);
    expect(isNavActive("/", item("home"))).toBe(true);
    expect(isNavActive("/orders", item("home"))).toBe(false);
  });
});

describe("yorliqli bandlar", () => {
  const href = (perms: string[], key: string) =>
    navigationFor(perms)
      .flatMap((g) => g.items)
      .find((i) => i.key === key)?.href;

  it("manzil — ruxsatli birinchi yorliq", () => {
    expect(href(["qy.view"], "returns")).toBe("/supplier-returns");
    expect(href(["hc.view", "qy.view"], "returns")).toBe("/write-offs");
    expect(href(["qm.view", "hc.view"], "returns")).toBe("/customer-returns");
    expect(href(["supplierBonus.confirm"], "supplier-debts")).toBe("/bonuses");
    // Koʻchirish — bitta roʻyxat har qanday koʻchirish ruxsati bilan
    expect(href(["transfer.zk"], "transfers")).toBe("/transfers");
  });
});

describe("UI-1 soddalashtirilgan menyu («Yangi imkoniyatlar» kaliti)", () => {
  const v2keys = (perms: string[], home?: string) => navigationFor(perms, home, true).flatMap((g) => g.items.map((i) => i.key));
  /** Direktor ruxsatlari (menyuga taʼsir qiladiganlari). */
  const director = [
    "messages.use",
    "panels.monitor",
    "orders.queue",
    "orders.manage",
    "approvals.director",
    "shipments.view",
    "labels.print",
    "receipt.view",
    "kk.view",
    "avgsales.view",
    "stock.view",
    "expiry.view",
    "transfer.view",
    "inventory.view",
    "qm.view",
    "hc.view",
    "qy.view",
    "zcodes.view",
    "opening.list",
    "payments.view",
    "cash.view",
    "bank.view",
    "invoices.view",
    "cdebt.view",
    "sdebt.view",
    "recon.view",
    "products.view",
    "clients.view",
    "suppliers.view",
    "prices.view",
    "prices.reference",
    "salesZones.view",
    "lookups.view",
    "reports.all",
    "reports.view",
    "kpi.view",
    "company.view",
    "branches.view",
    "warehouses.view",
    "staff.view",
    "roles.view",
    "audit.view",
    "settings.view",
  ];

  it("Direktor menyusi — snapshot (41 → 26 band, dizayn ui-1-direktor-menyu.png)", () => {
    const groups = navigationFor(director, "director", true).map((g) => [g.key ?? "-", g.items.map((i) => `${i.key}→${i.href}`)]);
    expect(groups).toMatchInlineSnapshot(`
      [
        [
          "-",
          [
            "home→/",
            "messages→/messages",
            "monitoring→/warehouse",
          ],
        ],
        [
          "sales",
          [
            "orders→/orders",
            "approvals→/approvals",
            "shipments→/shipments",
          ],
        ],
        [
          "warehouse",
          [
            "receipts→/receipts",
            "stock→/stock",
            "expiry→/expiry",
            "certificates→/certificates",
            "transfers→/transfers",
            "inventory-counts→/inventory-counts",
            "returns→/customer-returns",
          ],
        ],
        [
          "money",
          [
            "cashBank→/cash",
            "invoices→/invoices",
            "accounting→/accounting",
            "debts→/debts/customers",
          ],
        ],
        [
          "references",
          [
            "products→/products",
            "customers→/customers",
            "suppliers→/suppliers",
            "prices→/prices",
            "dictionaries→/dictionaries",
          ],
        ],
        [
          "analysis",
          [
            "directorAnalytics→/reports/director",
            "reports→/reports",
            "avgSales→/avg-sales",
            "kpi→/kpi",
          ],
        ],
        [
          "admin",
          [
            "staffRoles→/settings/employees",
            "settings→/settings",
          ],
        ],
      ]
    `);
    expect(v2keys(director, "director")).toHaveLength(28); // +V2-M3 «Buxgalteriya», +SERT «Sertifikatlar»
    expect(keys(director, "director").length).toBeGreaterThan(v2keys(director, "director").length);
  });

  it("hech bir sahifa yoʻqolmaydi: eski menyudagi har bir manzil yangi menyuda biror bandda faol", () => {
    const oldHrefs = navigation.flatMap((g) => g.items).map((i) => i.href);
    const v2items = navigationV2.flatMap((g) => g.items);
    for (const href of oldHrefs)
      expect(
        v2items.some((i) => isNavActive(href, i)),
        href,
      ).toBe(true);
    // Eski URL’lar (ichki sahifalar bilan) oʻz bandini yoqadi
    const item = (k: string) => v2items.find((i) => i.key === k)!;
    expect(isNavActive("/bank", item("cashBank"))).toBe(true);
    expect(isNavActive("/payments/12", item("cashBank"))).toBe(true);
    expect(isNavActive("/bonuses", item("debts"))).toBe(true);
    expect(isNavActive("/reconciliations/3", item("debts"))).toBe(true);
    expect(isNavActive("/expected-receipts/7", item("receipts"))).toBe(true);
    expect(isNavActive("/box-labels", item("shipments"))).toBe(true);
    expect(isNavActive("/sales-zones", item("prices"))).toBe(true);
    expect(isNavActive("/opening/5", item("settings"))).toBe(true);
    expect(isNavActive("/reserve-codes", item("settings"))).toBe(true);
    expect(isNavActive("/company", item("settings"))).toBe(true);
    expect(isNavActive("/settings/launch", item("settings"))).toBe(true);
    expect(isNavActive("/settings/roles/3", item("settings"))).toBe(false);
    expect(isNavActive("/settings/roles/3", item("staffRoles"))).toBe(true);
    expect(isNavActive("/panel-monitor", item("monitoring"))).toBe(true);
  });

  it("boshqa rollar: panel rollari oʻzgarmaydi, Ombor mudirida Monitor, Kassirda faqat ruxsatli yorliq", () => {
    expect(v2keys(["trip.driver"], "driver")).toEqual(["home", "driver"]);
    expect(v2keys(["orders.view", "picking.do"], "picker")).toEqual(["home", "picking"]);
    expect(v2keys(["orders.queue", "labels.print"], "keeper")).toEqual(["home", "warehouse", "orders", "shipments"]);
    // Filial rahbari: Monitor — «Kuzatuv» ichida
    expect(v2keys(["orders.queue", "panels.monitor"], "branch")).toEqual(["home", "monitoring", "orders"]);
    expect(hubTabsFor("monitoring", ["orders.queue", "panels.monitor"]).map((t) => t.href)).toEqual(["/warehouse", "/panel-monitor"]);
    // V2-M4-5: «Javobgarlik» — Qarzlar hub’ining varagʻi (kamomad/kassa nazoratchisi yoki Direktor)
    expect(hubTabsFor("debts", ["shortage.view"]).map((t) => t.href)).toEqual(["/custody"]);
    expect(hubTabsFor("debts", ["cdebt.view", "approvals.director"]).map((t) => t.href)).toEqual(["/debts/customers", "/custody"]);
    const debts = navigationV2.flatMap((g) => g.items).find((i) => i.key === "debts");
    expect(debts && isNavActive("/custody", debts)).toBe(true);
    // AI2-2: «Pul nazorati» — faqat alerts.money (Direktor, Bosh administrator)
    expect(hubTabsFor("debts", ["alerts.money"]).map((t) => t.href)).toEqual(["/money-alerts"]);
    expect(hubTabsFor("debts", ["approvals.director"]).map((t) => t.href)).toEqual(["/custody"]);
    expect(debts && isNavActive("/money-alerts", debts)).toBe(true);
    const cashier = navigationFor(["cash.view", "payments.view"], "cashier", true).flatMap((g) => g.items);
    expect(cashier.map((i) => i.key)).toEqual(["home", "cashBank"]);
    expect(hubTabsFor("cashBank", ["cash.view", "payments.view"]).map((t) => t.key)).toEqual(["cashBankCash", "cashBankPayments"]);
    // Faqat zaxira kodlar ruxsati — «Sozlamalar» → «Ishga tushirish»
    expect(
      navigationFor(["zcodes.view"], "", true)
        .flatMap((g) => g.items)
        .find((i) => i.key === "settings")?.href,
    ).toBe("/settings/launch");
  });

  it("boʻlim yorliqlari: faol yorliq ichki sahifalarda ham", () => {
    const settings = HUBS.settings;
    expect(isTabActive("/settings", settings[0]!)).toBe(true);
    expect(isTabActive("/settings/branches", settings[0]!)).toBe(false);
    expect(isTabActive("/opening/3", settings[1]!)).toBe(true);
    expect(isTabActive("/bonuses", HUBS.debts[1]!)).toBe(true);
  });
});

describe("KS1-2 kompaniya modullari", () => {
  const perms = ["marking.scan", "trip.driver", "expiry.view", "stock.view"];
  const keys = (modules?: string[], v2 = false) =>
    navigationFor(perms, undefined, v2, modules)
      .flatMap((g) => g.items)
      .map((i) => i.key);

  it("modul oʻchiq — bandi yoʻq, qolganlari joyida", () => {
    for (const v2 of [false, true]) {
      const off = keys([], v2);
      expect(off).not.toContain("marking");
      expect(off).toContain("driver"); // «Reysim» veb-paneli — ilova moduliga bogʻliq emas
      expect(off).not.toContain("expiry");
      expect(off).toContain("stock");
      const on = keys(["mod_marking", "mod_driver_app", "mod_batch_expiry"], v2);
      expect(on).toEqual(expect.arrayContaining(["marking", "expiry", "stock"]));
    }
  });

  it("SERT: Sertifikatlar — faqat yangi menyuda, farmatsevtika modulida va stock.view bilan", () => {
    expect(keys(["mod_pharma"], true)).toContain("certificates");
    expect(keys(["mod_batch_expiry"], true)).not.toContain("certificates");
    expect(keys(["mod_pharma"], false)).not.toContain("certificates");
    const other = navigationFor(["expiry.view"], undefined, true, ["mod_pharma"]).flatMap((g) => g.items.map((i) => i.key));
    expect(other).not.toContain("certificates");
  });

  it("modullar nomaʼlum (eski server) — filtr yoʻq", () => {
    expect(keys(undefined)).toEqual(expect.arrayContaining(["marking", "driver", "expiry"]));
  });
});
