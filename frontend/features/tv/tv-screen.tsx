"use client";

import { useQuery } from "@tanstack/react-query";
import { AlertTriangle, CircleCheck, Plus, Trophy, Truck } from "lucide-react";
import { useTranslations } from "next-intl";
import { type ReactNode, useEffect, useState } from "react";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDate, formatQuantity, formatTime } from "@/lib/format";
import { expectedPercent, isPositiveAmount, keyFromHash, moneyIn, percent, percentOf, shortMoney, waited } from "./tv-math";

// TVM-2: televizor ekranlari (1920×1080, qorongʻi fon, tugmasiz). Kalit havolaning # qismida; ekran har 30 soniyada yangilanadi.
type Info = components["schemas"]["TvInfo"];
type Warehouse = components["schemas"]["TvWarehouse"];
type Manager = components["schemas"]["TvManager"];

const HEADER = "X-Screen-Key";
const REFRESH_MS = 30_000;

function useNow(): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = window.setInterval(() => setNow(Date.now()), 15_000);
    return () => window.clearInterval(id);
  }, []);
  return now;
}

const KEY_STORE = "yuzplus.tv.key";

export function TvScreen() {
  const t = useTranslations("tv");
  const [key, setKey] = useState<string | null | undefined>(undefined);
  useEffect(() => {
    // Kalit havolaning # qismidan olinadi, darhol manzildan oʻchiriladi (tarix/ekranda koʻrinmasin) va shu oynada saqlanadi
    const read = () => {
      const fromHash = keyFromHash(window.location.hash);
      if (fromHash) {
        try {
          window.sessionStorage.setItem(KEY_STORE, fromHash);
        } catch {
          // saqlash yopiq — kalit faqat xotirada
        }
        window.history.replaceState(null, "", window.location.pathname + window.location.search);
        setKey(fromHash);
        return;
      }
      let stored: string | null = null;
      try {
        stored = window.sessionStorage.getItem(KEY_STORE);
      } catch {
        stored = null;
      }
      setKey(stored && stored.trim() ? stored.trim() : null);
    };
    read();
    window.addEventListener("hashchange", read);
    return () => window.removeEventListener("hashchange", read);
  }, []);

  const info = useQuery({
    queryKey: ["tv", "info", key],
    enabled: !!key,
    queryFn: () => unwrap(api.GET("/api/screen/info", { headers: { [HEADER]: key ?? "" } })),
    refetchInterval: 5 * 60_000,
    retry: (n, e) => !(e instanceof ApiError && (e.status === 401 || e.status === 403)) && n < 3,
  });

  return (
    <div className="theme-dark flex min-h-screen flex-col bg-background p-12 leading-[1.3] text-text-primary">
      {key === undefined ? null : !key ? (
        <Message text={t("noKey")} />
      ) : info.error ? (
        <Message text={problemText(info.error, t)} />
      ) : !info.data ? (
        <Message text={t("loading")} quiet />
      ) : info.data.kind === "MANAGER" ? (
        <ManagerScreen screenKey={key} info={info.data} />
      ) : (
        <WarehouseScreen screenKey={key} info={info.data} />
      )}
    </div>
  );
}

function problemText(e: unknown, t: ReturnType<typeof useTranslations<"tv">>): string {
  if (e instanceof ApiError && e.status === 401) return t("keyInvalid");
  if (e instanceof ApiError && e.status === 403) return t("off");
  return t("loadError");
}

function Message({ text, quiet }: { text: string; quiet?: boolean }) {
  return (
    <div className="flex min-h-[calc(100vh-6rem)] items-center justify-center">
      <p className={`max-w-[1200px] text-center text-[40px] leading-[52px] ${quiet ? "text-text-secondary" : "text-text-primary"}`}>
        {quiet ? null : <AlertTriangle aria-hidden className="mx-auto mb-6 size-16 text-warning" strokeWidth={1.5} />}
        {text}
      </p>
    </div>
  );
}

function Header({ title, live, now }: { title: string; live: boolean; now: number }) {
  const t = useTranslations("tv");
  return (
    <header className="mb-10 flex items-center justify-between">
      <div className="flex items-center gap-6">
        <span className="flex items-center gap-1 text-[40px] font-semibold">
          <Plus aria-hidden className="size-10" strokeWidth={3} />
          100+
        </span>
        <span className="text-[32px] text-text-secondary">{title}</span>
      </div>
      <div className="flex items-center gap-10">
        <span className={`flex items-center gap-3 text-[24px] ${live ? "text-success" : "text-warning"}`}>
          <span aria-hidden className={`size-4 rounded-full ${live ? "bg-success" : "bg-warning"}`} />
          {live ? t("live") : t("offline")}
        </span>
        <span className="text-[56px] font-semibold tabular-nums">{formatTime(new Date(now))}</span>
      </div>
    </header>
  );
}

function useScreen<T>(path: "/api/screen/warehouse" | "/api/screen/manager", screenKey: string) {
  return useQuery({
    queryKey: ["tv", path, screenKey],
    queryFn: () => unwrap(api.GET(path, { headers: { [HEADER]: screenKey } })) as Promise<T>,
    refetchInterval: REFRESH_MS,
    refetchIntervalInBackground: true,
    retry: 2,
  });
}

function Card({ children, tone, className = "" }: { children: ReactNode; tone?: "danger"; className?: string }) {
  return (
    <section
      className={`rounded-2xl border-2 p-8 ${tone === "danger" ? "border-danger bg-danger-bg" : "border-border bg-surface"} ${className}`}
    >
      {children}
    </section>
  );
}

function wait(sinceIso: string, now: number, t: ReturnType<typeof useTranslations<"tv">>): string {
  const w = waited(sinceIso, now);
  if (w.days > 0) return w.hours > 0 ? t("daysHours", { d: w.days, h: w.hours }) : t("days", { n: w.days });
  if (w.hours > 0) return t("hours", { n: w.hours });
  return t("minutes", { n: w.minutes });
}

// ---------------------------------------------------------------- ombor (pul va tannarx yoʻq)

function WarehouseScreen({ screenKey, info }: { screenKey: string; info: Info }) {
  const t = useTranslations("tv");
  const now = useNow();
  const q = useScreen<Warehouse>("/api/screen/warehouse", screenKey);
  const d = q.data;
  const title = `${info.branchName ?? t("company")} · ${t("today", { date: formatDate(new Date(now)) })}`;
  if (!d) return q.error ? <Message text={problemText(q.error, t)} /> : <Message text={t("loading")} quiet />;
  const more = Math.max(0, d.queued - d.queue.length);
  return (
    <>
      <Header title={title} live={!q.isError} now={now} />
      <div className="grid grid-cols-4 gap-6">
        <Card tone={d.late > 0 ? "danger" : undefined} className={d.late > 0 ? "motion-safe:animate-pulse" : ""}>
          <Kpi label={t("wh.queued")} value={formatQuantity(d.queued)} />
          <p className={`mt-2 text-[24px] ${d.late > 0 ? "text-danger" : "text-text-secondary"}`}>
            {d.late > 0 ? t("wh.lateHint", { n: formatQuantity(d.late), days: d.lateDays }) : t("wh.noLate")}
          </p>
        </Card>
        <Card>
          <Kpi label={t("wh.picking")} value={formatQuantity(d.picking)} accent />
          <p className="mt-2 text-[24px] text-text-secondary">{t("wh.pickers", { n: formatQuantity(d.pickers) })}</p>
        </Card>
        <Card>
          <Kpi label={t("wh.picked")} value={formatQuantity(d.pickedToday)} />
          <p className="mt-2 text-[24px] text-text-secondary">{t("wh.pickedHint")}</p>
        </Card>
        <Card>
          {d.onTime ? (
            <>
              <Kpi
                label={t("wh.onTime")}
                value={t("wh.onTimePct", { n: d.onTime.pct })}
                tone={d.onTime.pct >= 90 ? "success" : "warning"}
              />
              <p className="mt-2 text-[24px] text-text-secondary">
                {t("wh.onTimeHint", { all: formatQuantity(d.onTime.measured), ok: formatQuantity(d.onTime.onTime) })}
              </p>
            </>
          ) : (
            <>
              <Kpi label={t("wh.onTime")} value="—" />
              <p className="mt-2 text-[24px] text-text-secondary">{t("wh.onTimeNone")}</p>
            </>
          )}
        </Card>
      </div>
      <div className="mt-6 grid flex-1 grid-cols-[1.25fr_1fr_0.9fr] gap-6">
        <Card>
          <h2 className="mb-4 text-[30px] font-semibold">{t("wh.pickingList")}</h2>
          {d.pickingNow.length === 0 ? <p className="text-[24px] text-text-secondary">{t("wh.nobody")}</p> : null}
          {d.pickingNow.map((p) => {
            const spent = p.startedAt ? waited(p.startedAt, now) : null;
            const over = spent !== null && p.minutes != null && spent.days * 1440 + spent.hours * 60 + spent.minutes > p.minutes;
            return (
              <div key={p.number} className="grid grid-cols-[1fr_220px_auto] items-center gap-6 border-t border-border py-4">
                <div>
                  <div className="text-[28px] font-semibold">{p.picker ?? "—"}</div>
                  <div className="text-[20px] text-text-secondary">
                    {p.number} · «{p.customer}»
                  </div>
                </div>
                <div className="flex items-center gap-4">
                  <div className="h-3 flex-1 rounded-full bg-primary-soft">
                    <div className="h-3 rounded-full bg-primary" style={{ width: `${percentOf(p.picked, p.lines) ?? 0}%` }} />
                  </div>
                  <span className="text-[24px] tabular-nums">
                    {p.picked}/{p.lines}
                  </span>
                </div>
                {p.startedAt ? (
                  <span
                    className={`rounded-full px-4 py-1 text-[22px] font-semibold ${over ? "bg-warning-bg text-warning" : "bg-success-bg text-success"}`}
                  >
                    {wait(p.startedAt, now, t)}
                  </span>
                ) : (
                  <span />
                )}
              </div>
            );
          })}
        </Card>
        <Card>
          <h2 className="mb-4 text-[30px] font-semibold">
            {t("wh.queueList")} <span className="text-[22px] font-normal text-text-secondary">— {t("wh.queueHint")}</span>
          </h2>
          {d.queue.length === 0 ? <p className="text-[24px] text-text-secondary">{t("wh.empty")}</p> : null}
          {d.queue.map((o) => (
            <div key={o.number} className="flex items-center justify-between gap-4 border-t border-border py-4">
              <div>
                <div className="text-[28px] font-semibold">{o.number}</div>
                <div className="text-[20px] text-text-secondary">
                  «{o.customer}» · {t("wh.lines", { n: formatQuantity(o.lines) })}
                </div>
              </div>
              <span
                className={`rounded-full px-4 py-1 text-[22px] font-semibold ${o.late ? "bg-danger-bg text-danger" : "bg-warning-bg text-warning"}`}
              >
                {wait(o.since, now, t)}
              </span>
            </div>
          ))}
          {more > 0 ? <p className="pt-4 text-[24px] text-text-secondary">{t("wh.more", { n: formatQuantity(more) })}</p> : null}
        </Card>
        <Card>
          <h2 className="mb-4 flex items-center gap-3 text-[30px] font-semibold">
            <Trophy aria-hidden className="size-8 text-warning" strokeWidth={1.5} />
            {t("wh.leaders")}
          </h2>
          {d.leaders.length === 0 ? <p className="text-[24px] text-text-secondary">{t("wh.noLeaders")}</p> : null}
          {d.leaders.map((l) => (
            <div key={l.place} className="flex items-center gap-5 border-t border-border py-4">
              <span className="flex size-14 items-center justify-center rounded-full bg-primary-soft text-[28px] font-semibold">
                {l.place}
              </span>
              <span className="flex-1 text-[30px] font-semibold">{l.name}</span>
              <span className="text-[34px] font-semibold tabular-nums">{formatQuantity(l.orders)}</span>
            </div>
          ))}
          <h2 className="mt-8 mb-2 text-[30px] font-semibold">{t("wh.next")}</h2>
          <Stage label={t("wh.marking")} n={d.marking} />
          <Stage label={t("wh.checking")} n={d.checking + d.documenting} />
          <Stage label={t("wh.loading")} n={d.loading} />
        </Card>
      </div>
    </>
  );
}

const KPI_TONE = { success: "text-success", warning: "text-warning" } as const;

function Kpi({ label, value, accent, tone }: { label: string; value: string; accent?: boolean; tone?: keyof typeof KPI_TONE }) {
  return (
    <>
      <p className="text-[26px] text-text-secondary">{label}</p>
      <p className={`text-[96px] leading-[104px] font-semibold tabular-nums ${tone ? KPI_TONE[tone] : accent ? "text-primary" : ""}`}>
        {value}
      </p>
    </>
  );
}

function Stage({ label, n }: { label: string; n: number }) {
  return (
    <div className="flex items-center justify-between border-t border-border py-3 text-[24px]">
      <span>{label}</span>
      <span className="text-[32px] font-semibold tabular-nums">{formatQuantity(n)}</span>
    </div>
  );
}

// ---------------------------------------------------------------- rahbar

function Money({ amount, big }: { amount: string; big?: boolean }) {
  const t = useTranslations("tv");
  const s = shortMoney(amount);
  return (
    <p className="flex items-baseline gap-5">
      <span className={`${big ? "text-[136px] leading-[140px]" : "text-[96px] leading-[104px]"} font-semibold tabular-nums`}>
        {s.value}
      </span>
      <span className="text-[44px] text-text-secondary">{s.unit === "mlrd" ? t("unitMlrd") : t("unitMln")}</span>
    </p>
  );
}

function money(amount: string, t: ReturnType<typeof useTranslations<"tv">>): { value: string; unit: string } {
  const s = shortMoney(amount);
  return { value: s.value, unit: s.unit === "mlrd" ? t("unitMlrd") : t("unitMln") };
}

function Verdict({ good, children }: { good: boolean; children: ReactNode }) {
  return <p className={`text-[32px] font-semibold ${good ? "text-success" : "text-danger"}`}>{children}</p>;
}

function ManagerScreen({ screenKey, info }: { screenKey: string; info: Info }) {
  const t = useTranslations("tv");
  const now = useNow();
  const q = useScreen<Manager>("/api/screen/manager", screenKey);
  const d = q.data;
  const title = `${t("today", { date: formatDate(new Date(now)) })} · ${info.branchName ?? t("company")}`;
  if (!d) return q.error ? <Message text={problemText(q.error, t)} /> : <Message text={t("loading")} quiet />;

  const change = percent(d.sales.today, d.sales.yesterdaySameTime);
  const y = money(d.sales.yesterdaySameTime, t);
  const share = percent(d.collectedToday, d.sales.today);
  const unit = shortMoney(d.collectedToday).unit;
  const split = t("mg.split", {
    cash: moneyIn(d.collectedBy.cash, unit),
    bank: moneyIn(d.collectedBy.bank, unit),
    card: moneyIn(d.collectedBy.card, unit),
  });
  const m = d.month;
  const done = m.plan ? percent(m.sales, m.plan) : null;
  const expected = expectedPercent(m.elapsedDays, m.monthDays);
  const forecastPct = m.plan ? percent(m.forecast, m.plan) : null;
  const f = money(m.forecast, t);
  const overdue = shortMoney(d.attention.overdueDebt);
  const hasOverdue = isPositiveAmount(d.attention.overdueDebt);
  const allGood = d.attention.lateOrders === 0 && !hasOverdue && d.attention.approvals === 0;
  const del = d.delivery;

  return (
    <>
      <Header title={title} live={!q.isError} now={now} />
      <div className="grid flex-1 grid-cols-2 grid-rows-2 gap-6">
        <Card>
          <p className="text-[30px] text-text-secondary">{t("mg.sales")}</p>
          <Money amount={d.sales.today} big />
          <div className="mt-10">
            {change === null ? (
              <Verdict good>{t("mg.salesNoYesterday")}</Verdict>
            ) : change > 100 ? (
              <Verdict good>▲ {t("mg.salesUp", { n: change - 100 })}</Verdict>
            ) : change < 100 ? (
              <Verdict good={false}>▼ {t("mg.salesDown", { n: 100 - change })}</Verdict>
            ) : (
              <Verdict good>{t("mg.salesSame")}</Verdict>
            )}
            <p className="text-[24px] text-text-secondary">{t("mg.yesterday", { value: y.value, unit: y.unit })}</p>
          </div>
        </Card>
        <Card>
          <p className="text-[30px] text-text-secondary">{t("mg.money")}</p>
          <Money amount={d.collectedToday} big />
          <div className="mt-10">
            <p className="text-[32px] font-semibold tabular-nums">{split}</p>
            <p className={`text-[24px] ${share !== null && share < 50 ? "text-danger" : "text-text-secondary"}`}>
              {share === null
                ? isPositiveAmount(d.collectedToday)
                  ? t("mg.moneyNoSales")
                  : t("mg.moneyNone")
                : share >= 50
                  ? t("mg.moneyShare", { n: share })
                  : t("mg.moneyLow", { n: share })}
            </p>
          </div>
        </Card>
        <Card>
          <p className="text-[30px] text-text-secondary">{t("mg.plan")}</p>
          {done === null ? (
            <p className="mt-6 text-[40px] text-text-secondary">{t("mg.planNone")}</p>
          ) : (
            <>
              <p className="flex items-baseline gap-5">
                <span
                  className={`text-[120px] leading-[128px] font-semibold ${(forecastPct ?? 0) >= 100 ? "text-success" : "text-danger"}`}
                >
                  {(forecastPct ?? 0) >= 100 ? t("mg.planYes") : t("mg.planNo")}
                </span>
                <span className="text-[44px] text-text-secondary">{t("mg.planDone", { n: done })}</span>
              </p>
              <div className="relative mt-4 h-6 rounded-full bg-primary-soft">
                <div className="h-6 rounded-full bg-success" style={{ width: `${Math.min(100, done)}%` }} />
                <div aria-hidden className="absolute -top-2 h-10 w-1 bg-text-primary" style={{ left: `${Math.min(100, expected)}%` }} />
              </div>
              <p className="mt-3 text-[24px] text-text-secondary">
                {t("mg.planMark", { n: expected })} {done >= expected ? t("mg.ahead") : t("mg.behind")}
              </p>
            </>
          )}
          <div className="mt-6">
            <Verdict good={forecastPct === null || forecastPct >= 100}>
              {forecastPct === null
                ? t("mg.forecastNoPlan", { value: f.value, unit: f.unit })
                : t("mg.forecast", { value: f.value, unit: f.unit, n: forecastPct })}
            </Verdict>
          </div>
        </Card>
        <Card tone={allGood ? undefined : "danger"}>
          <p className="text-[30px] text-text-secondary">{t("mg.attention")}</p>
          {allGood ? (
            <p className="mt-8 flex items-center gap-4 text-[48px] font-semibold text-success">
              <CircleCheck aria-hidden className="size-14" strokeWidth={1.5} />
              {t("mg.allGood")}
            </p>
          ) : (
            <>
              {d.attention.approvals > 0 ? (
                <AttentionRow
                  tone="warning"
                  label={t("mg.approvals")}
                  value={t("mg.count", { n: formatQuantity(d.attention.approvals) })}
                />
              ) : null}
              {hasOverdue ? (
                <AttentionRow
                  label={t("mg.overdue", {
                    value: overdue.value,
                    unit: overdue.unit === "mlrd" ? t("unitMlrd") : t("unitMln"),
                  })}
                  value={t("mg.count", { n: formatQuantity(d.attention.overdueCustomers) })}
                />
              ) : null}
              {d.attention.lateOrders > 0 ? (
                <AttentionRow
                  label={t("mg.lateOrders", { days: d.attention.lateDays })}
                  value={t("mg.count", { n: formatQuantity(d.attention.lateOrders) })}
                />
              ) : null}
            </>
          )}
        </Card>
      </div>
      {del.total > 0 || d.bestBranch ? (
        <div className="mt-6 flex items-center gap-12 rounded-2xl bg-surface px-8 py-5 text-[28px]">
          {del.total > 0 ? (
            <span className="flex items-center gap-4">
              <Truck aria-hidden className="size-8 text-primary" strokeWidth={1.5} />
              <span className="tabular-nums">
                {t("mg.delivered", { done: formatQuantity(del.delivered), total: formatQuantity(del.total) })}
                {del.driversOnRoad > 0 ? ` · ${t("mg.drivers", { n: formatQuantity(del.driversOnRoad) })}` : null}
              </span>
            </span>
          ) : null}
          {d.bestBranch ? (
            <span className="flex items-center gap-4">
              <Trophy aria-hidden className="size-8 text-warning" strokeWidth={1.5} />
              {t("mg.bestBranch", { name: d.bestBranch.name, ...money(d.bestBranch.sales, t) })}
            </span>
          ) : null}
        </div>
      ) : null}
    </>
  );
}

function AttentionRow({ label, value, tone = "danger" }: { label: string; value: string; tone?: "danger" | "warning" }) {
  return (
    <div className="flex items-center justify-between gap-6 border-t border-border py-5 text-[32px]">
      <span className="flex items-center gap-4">
        <span aria-hidden className={`size-4 shrink-0 rounded-full ${tone === "warning" ? "bg-warning" : "bg-danger"}`} />
        {label}
      </span>
      <span className={`text-[40px] font-semibold whitespace-nowrap ${tone === "warning" ? "text-warning" : "text-danger"}`}>{value}</span>
    </div>
  );
}
