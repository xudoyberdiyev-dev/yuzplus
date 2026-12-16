// Haydovchi Android ilovasi — oʻqitish skrinshotlari (Expo web eksporti + Playwright, API — namuna maʼlumot bilan mock).
// Ishlatish: node shot-mobile.cjs <dist> <out-dir>
const http = require("http");
const fs = require("fs");
const path = require("path");
const { chromium } = require("playwright");

const [, , DIST, OUT] = process.argv;
fs.mkdirSync(OUT, { recursive: true });

const types = { ".js": "text/javascript", ".html": "text/html", ".css": "text/css", ".ttf": "font/ttf", ".png": "image/png", ".ico": "image/x-icon", ".json": "application/json" };
const server = http.createServer((req, res) => {
  let p = decodeURIComponent(req.url.split("?")[0]);
  let f = path.join(DIST, p);
  if (!f.startsWith(DIST) || !fs.existsSync(f) || fs.statSync(f).isDirectory()) {
    const html = path.join(DIST, p + ".html");
    f = fs.existsSync(html) ? html : path.join(DIST, "index.html");
  }
  res.writeHead(200, { "Content-Type": types[path.extname(f)] ?? "application/octet-stream" });
  fs.createReadStream(f).pipe(res);
});

// ---------- namuna maʼlumot ----------
const today = "2026-12-16";
const me = { id: 41, fullName: "Namuna Haydovchi 1", login: "haydovchi1", allBranches: false, branchId: 1, mustChangePassword: false, permissions: ["trip.driver"], role: { code: "DRIVER", home: "driver", name: "Haydovchi" } };
const stop = (o) => ({ photos: 0, signed: false, lines: 3, qty: 24, region: "Toshkent sh.", ...o });
const baseStops = [
  stop({ id: 101, seq: 1, orderId: 501, orderNumber: "BY-TSH-000412", waybillNumber: "YX-TSH-000388", customer: "Namuna Farm 1", address: "Chilonzor tumani, Namuna koʻchasi 12", phone: "+998 90 000 00 01", paymentType: "CASH", total: "1250000.00", places: 3 }),
  stop({ id: 102, seq: 2, orderId: 502, orderNumber: "BY-TSH-000415", waybillNumber: "YX-TSH-000390", customer: "Namuna Farm 2", address: "Yunusobod tumani, Namuna koʻchasi 7", phone: "+998 90 000 00 02", paymentType: "TRANSFER", total: "2480000.00", places: 5, lines: 6, qty: 60 }),
  stop({ id: 103, seq: 3, orderId: 503, orderNumber: "BY-TSH-000418", waybillNumber: "YX-TSH-000393", customer: "Namuna Farm 3", address: "Mirzo Ulugʻbek tumani, Namuna koʻchasi 3", phone: "+998 90 000 00 03", paymentType: "CASH", total: "640000.00", places: 2, lines: 2, qty: 12 }),
];
const trip = (status, stops) => ({
  id: 77, number: "RS-TSH-000077", branchId: 1, createdAt: `${today}T03:10:00Z`, createdBy: "Namuna Ombor mudiri", driver: me.fullName, driverId: 41, driverPhone: "+998 90 000 00 41",
  plateNumber: "01 A 123 BC", vehicle: "Namuna Furgon", vehicleId: 3, vehicleModel: "Labo", refrigerator: false, tripDate: today, places: 10, total: "4370000.00",
  status, stops, points: [], startedAt: status === "PLANNED" ? undefined : `${today}T04:05:00Z`,
});
const S = {};
S.planned = trip("PLANNED", baseStops.map((s) => ({ ...s })));
S.loadedPart = trip("PLANNED", baseStops.map((s, i) => (i === 0 ? { ...s, loadedAt: `${today}T03:40:00Z` } : { ...s })));
const loaded = baseStops.map((s) => ({ ...s, loadedAt: `${today}T03:40:00Z` }));
S.transit = trip("IN_TRANSIT", loaded.map((s) => ({ ...s })));
S.loadedAll = trip("PLANNED", loaded.map((s, i) => (i === 1 ? { ...s, loadedPlaces: 4, loadNote: "1 quti hujjatda bor, omborda topilmadi" } : { ...s })));
S.transitPhoto = trip("IN_TRANSIT", loaded.map((s, i) => (i === 0 ? { ...s, photos: 2, signed: true } : { ...s })));
S.transit2 = trip("IN_TRANSIT", loaded.map((s, i) => (i === 0 ? { ...s, outcome: "DELIVERED", cashCollected: "1250000.00", photos: 2, signed: true } : { ...s })));
S.allDone = trip("IN_TRANSIT", loaded.map((s, i) => (i === 0 ? { ...s, outcome: "DELIVERED", cashCollected: "1250000.00", photos: 2, signed: true } : i === 1 ? { ...s, outcome: "PARTIAL", outcomeReason: "Mijoz 1 dorini olmadi", returnNumber: "QM-TSH-000021", returnTotal: "180000.00", photos: 1 } : { ...s, outcome: "UNDELIVERED", outcomeReason: "Dorixona yopiq" })));
S.returnWait = { ...S.allDone, status: "RETURN_WAIT" };

const history = [
  { id: 76, number: "RS-TSH-000076", branchId: 1, createdAt: "2026-12-15T03:00:00Z", delivered: 4, marked: 4, orders: 4, places: 12, plateNumber: "01 A 123 BC", refrigerator: false, status: "DONE", total: "5120000.00", tripDate: "2026-12-15", vehicle: "Namuna Furgon", driver: me.fullName },
  { id: 74, number: "RS-TSH-000074", branchId: 1, createdAt: "2026-12-14T03:00:00Z", delivered: 3, marked: 3, orders: 3, places: 8, plateNumber: "01 A 123 BC", refrigerator: false, status: "DONE", total: "3010000.00", tripDate: "2026-12-14", vehicle: "Namuna Furgon", driver: me.fullName },
];
const lines = [
  { id: 1, product: "Namuna Paratsetamol 500 mg №20", batch: "NP-2611", qty: 10, price: "45000.00", amount: "450000.00", marked: true },
  { id: 2, product: "Namuna Ibuprofen 200 mg №30", batch: "NI-2604", qty: 8, price: "62500.00", amount: "500000.00", marked: true },
  { id: 3, product: "Namuna Vitamin C 100 mg №50", batch: "NV-2702", qty: 6, price: "50000.00", amount: "300000.00", marked: false },
];
const exp = (o) => ({ driver: me.fullName, overLimit: false, photos: 1, settled: false, tripId: 77, tripNumber: "RS-TSH-000077", vehicle: "01 A 123 BC", ...o });
const expenses = [
  exp({ id: 9, kind: "FUEL", amount: "300000.00", liters: "25.00", price: "12000.00", odometer: 84210, source: "ADVANCE", spentAt: `${today}T05:20:00Z`, status: "PENDING" }),
  exp({ id: 8, kind: "MEAL", amount: "45000.00", source: "OWN", spentAt: `${today}T07:30:00Z`, status: "APPROVED", decidedBy: "Namuna Kassir" }),
  exp({ id: 7, kind: "TOLL", amount: "20000.00", source: "ADVANCE", spentAt: "2026-12-15T06:00:00Z", status: "APPROVED", tripId: 76, tripNumber: "RS-TSH-000076", settled: true }),
];
const money = { tripId: 77, tripNumber: "RS-TSH-000077", branchId: 1, driver: me.fullName, tripStatus: "IN_TRANSIT", advanceOpen: "500000.00", expensesOpen: "300000.00", pending: 1, advances: [{ id: 1, amount: "500000.00", createdAt: `${today}T03:50:00Z`, cashOp: "KC-TSH-000120", createdBy: "Namuna Kassir", note: "Yoqilgʻi uchun", settled: false }], expenses: expenses.slice(0, 2) };
const persons = [
  { id: 2, fullName: "Namuna Ombor mudiri", roleCode: "KEEPER", roleName: "Ombor mudiri", branchId: 1, branchName: "Toshkent" },
  { id: 3, fullName: "Namuna Operator 1", roleCode: "OPERATOR", roleName: "Operator", branchId: 1, branchName: "Toshkent" },
  { id: 4, fullName: "Namuna Filial rahbari", roleCode: "BRANCH", roleName: "Filial rahbari", branchId: 1, branchName: "Toshkent" },
];
const threads = [
  { id: 31, kind: "DIRECT", audience: "PERSON", others: [persons[0]], participantCount: 2, unread: 1, lastKind: "MESSAGE", lastMessageAt: `${today}T08:12:00Z`, lastSenderName: "Namuna Ombor mudiri", lastText: "Namuna Farm 2 ga 1 quti qoʻshimcha bor, olib keting" },
  { id: 30, kind: "DIRECT", audience: "PERSON", others: [persons[1]], participantCount: 2, unread: 0, lastKind: "MESSAGE", lastMessageAt: `${today}T06:40:00Z`, lastSenderName: me.fullName, lastText: "Namuna Farm 1 ga yetkazdim" },
];
const msg = (id, senderId, senderName, body, at) => ({ id, threadId: 31, senderId, senderName, body, createdAt: `${today}T${at}:00Z`, kind: "MESSAGE", assignees: [], files: [], mentions: [], readCount: 1, recipientCount: 1, editable: senderId === 41 });
const threadDetail = { thread: threads[0], participants: [persons[0], { id: 41, fullName: me.fullName, roleName: "Haydovchi" }], hasMore: false, messages: [msg(1, 41, me.fullName, "Yukladim, yoʻlga chiqdim", "04:05"), msg(2, 2, "Namuna Ombor mudiri", "Namuna Farm 2 ga 1 quti qoʻshimcha bor, olib keting", "08:12")] };

let state = "transit";
function respond(url, method) {
  const p = new URL(url).pathname;
  if (p === "/api/mobile/auth/login") return { token: "namuna-token", me };
  if (p === "/api/trips/mine") return state === "none" ? null : S[state];
  if (p === "/api/trips/mine/history") return history;
  if (/\/api\/trips\/\d+\/stops\/\d+\/lines/.test(p)) return lines;
  if (/\/api\/trips\/\d+\/money/.test(p)) return money;
  if (p.startsWith("/api/driver/expenses")) return method === "GET" ? { month: "2026-12", total: "365000.00", approved: "65000.00", pending: "300000.00", pendingCount: 1, items: expenses } : { id: 10 };
  if (p === "/api/messages/unread") return { messages: 1, openTasks: 0 };
  if (p === "/api/messages/threads") return { items: threads };
  if (/\/api\/messages\/threads\/\d+$/.test(p)) return threadDetail;
  if (p === "/api/messages/recipients") return { people: persons, roles: [], branches: [], canBroadcast: false };
  if (p.startsWith("/api/trips/")) return S[state];
  return {};
}

(async () => {
  await new Promise((r) => server.listen(8089, r));
  const browser = await chromium.launch();
  const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true, locale: "uz-UZ", timezoneId: "Asia/Tashkent", geolocation: { latitude: 41.31, longitude: 69.24 }, permissions: ["geolocation"] });
  await ctx.route("http://mock.local/**", async (route) => {
    const req = route.request();
    if (req.method() === "OPTIONS") return route.fulfill({ status: 204, headers: { "access-control-allow-origin": "*", "access-control-allow-headers": "*", "access-control-allow-methods": "*" } });
    const body = respond(req.url(), req.method());
    if (body === null) return route.fulfill({ status: 204, headers: { "access-control-allow-origin": "*" } });
    return route.fulfill({ status: 200, contentType: "application/json", headers: { "access-control-allow-origin": "*" }, body: JSON.stringify(body) });
  });
  const page = await ctx.newPage();
  page.on("pageerror", (e) => console.log("pageerror", e.message));
  const base = "http://localhost:8089";
  const shot = async (name) => {
    await page.waitForTimeout(900);
    await page.screenshot({ path: path.join(OUT, name + ".png") });
    console.log("ok", name);
  };
  const go = async (url, st) => {
    if (st) state = st;
    await page.goto(base + url, { waitUntil: "networkidle" });
  };
  const steps = (process.env.STEPS ?? "").split(",").filter(Boolean);
  const want = (n) => steps.length === 0 || steps.includes(n);
  // 1. Login (sessiyasiz)
  await go("/login");
  if (want("01-login")) await shot("01-login");
  // sessiya
  await page.evaluate((m) => { localStorage.setItem("yuzplus.token", "namuna-token"); localStorage.setItem("yuzplus.me", JSON.stringify(m)); }, me);
  await go("/pin-set");
  if (want("02-pin-set")) await shot("02-pin-set");
  globalThis.__page = page;
  module.exports.ctx = { page, go, shot, want, setState: (s) => (state = s) };
  await require(process.env.FLOW ?? require("path").join(__dirname, "flow.cjs"))(module.exports.ctx);
  await browser.close();
  server.close();
})().catch((e) => { console.error(e); process.exit(1); });
