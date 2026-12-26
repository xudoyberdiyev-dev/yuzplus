import { expect, test, type Page, type Request } from "@playwright/test";
import { loginAs } from "./login";

/**
 * TZ5-0 / TZ5-4: asosiy sahifalarda brauzerdan ketadigan /api soʻrovlari soni va sahifa toʻliq yuklanguncha vaqt (CI e2e logida
 * «TZ5|…» qatorlari — hisobotdagi «oldin → keyin» jadvali shulardan). SSE oqimi (/stream) hisobga olinmaydi.
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";

type Measure = { count: number; ms: number; paths: string[] };

async function measure(page: Page, path: string): Promise<Measure> {
  const seen: string[] = [];
  const pending = new Set<Request>();
  let last = Date.now();
  const isApi = (r: Request) => {
    const u = new URL(r.url());
    return u.pathname.startsWith("/api/") && !u.pathname.endsWith("/stream");
  };
  const onRequest = (r: Request) => {
    if (!isApi(r)) return;
    const u = new URL(r.url());
    seen.push(u.pathname);
    pending.add(r);
    last = Date.now();
  };
  const onDone = (r: Request) => {
    if (pending.delete(r)) last = Date.now();
  };
  page.on("request", onRequest);
  page.on("requestfinished", onDone);
  page.on("requestfailed", onDone);
  const start = Date.now();
  await page.goto(path);
  const deadline = start + 20_000;
  while (Date.now() < deadline && (pending.size > 0 || Date.now() - last < 1_000 || seen.length === 0)) {
    await page.waitForTimeout(100);
  }
  const ms = last - start;
  page.off("request", onRequest);
  page.off("requestfinished", onDone);
  page.off("requestfailed", onDone);
  return { count: seen.length, ms, paths: [...new Set(seen)].sort() };
}

const CASES: Array<[string, string[]]> = [
  ["director.1", ["/", "/reports/director", "/orders"]],
  ["manager.1", ["/"]],
  ["marker.1", ["/"]],
  ["picker.1", ["/"]],
];

for (const [user, paths] of CASES) {
  test(`TZ5 soʻrovlar soni — ${user}`, async ({ page }) => {
    await loginAs(page, user, PASSWORD);
    for (const path of paths) {
      // Birinchisi isitish (kompilyatsiya/kesh), ikkinchisi oʻlchanadi
      await measure(page, path);
      const m = await measure(page, path);
      console.log(`TZ5|${user}|${path}|${m.count}|${m.ms}|${m.paths.join(",")}`);
      expect(m.count).toBeGreaterThan(0);
    }
  });
}
