"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CalendarClock, KeyRound, PlugZap, RefreshCw, ShieldCheck, Unplug } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Modal } from "@/components/ui/modal";
import { Switch } from "@/components/ui/selection-controls";
import { ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { formatDate, formatDateTime } from "@/lib/format";
import { useBranchStore } from "@/lib/stores/branch";
import {
  type BranchIntegrations,
  type ConnectionView,
  expiryIcon,
  expiryTone,
  firstUrgentCard,
  isKeyExpired,
  isKeyUrgent,
  keyDays,
  keyProblem,
  maskedKey,
  type Provider,
  statusOf,
} from "./integrations-model";

const QUERY_KEY = "integrations";

/** INT-0: Sozlamalar → «Integratsiyalar» («Yangi imkoniyatlar» kaliti, `integrations.manage`). */
export function IntegrationsPage() {
  const t = useTranslations("integrations");
  const me = useMe();
  const v2 = useFeature("new_features");
  const selected = useBranchStore((s) => s.branchId);
  const allowed = !!me.data && v2 && can(me.data, "integrations.manage");
  const branchId = me.data?.allBranches ? (selected ?? undefined) : undefined;

  const list = useQuery({
    queryKey: [QUERY_KEY, branchId ?? null],
    enabled: allowed,
    queryFn: () => unwrap(api.GET("/api/integrations", { params: { query: { branchId } } })),
  });

  const primaryCard = list.data ? firstUrgentCard(list.data.branches) : null;

  if (me.data && !v2) return <ForbiddenState description={t("featureOff")} />;
  if (me.data && !allowed) return <ForbiddenState />;

  return (
    <div className="flex max-w-5xl flex-col gap-4">
      <p className="text-body text-text-secondary">{t("intro")}</p>
      {list.isError ? (
        <ErrorState error={list.error} onRetry={() => void list.refetch()} />
      ) : !list.data ? (
        <div className="grid gap-4 md:grid-cols-2" aria-busy="true">
          <Skeleton className="h-56" />
          <Skeleton className="h-56" />
        </div>
      ) : (
        <>
          {!list.data.masterKeyConfigured ? (
            <Alert tone="warning" title={t("masterKeyMissingTitle")}>
              {t("masterKeyMissingText")}
            </Alert>
          ) : null}
          {list.data.branches.length === 0 ? (
            <Alert tone="info" title={t("noBranchTitle")}>
              {t("noBranchText")}
            </Alert>
          ) : null}
          {list.data.branches.map((b) => (
            <BranchBlock
              key={b.branchId}
              branch={b}
              showHeading={list.data.branches.length > 1}
              canEnterKey={list.data.masterKeyConfigured}
              strictAvailable={list.data.strictCodesAvailable}
              primaryCard={primaryCard}
            />
          ))}
        </>
      )}
    </div>
  );
}

function BranchBlock({
  branch,
  showHeading,
  canEnterKey,
  strictAvailable,
  primaryCard,
}: {
  branch: BranchIntegrations;
  showHeading: boolean;
  canEnterKey: boolean;
  strictAvailable: boolean;
  primaryCard: string | null;
}) {
  const t = useTranslations("integrations");
  return (
    <section className="flex flex-col gap-3" aria-label={branch.branchName}>
      {showHeading ? (
        <h2 className="text-section-title">
          {branch.branchName} <span className="text-caption font-normal text-text-secondary">{t("tin", { tin: branch.tin })}</span>
        </h2>
      ) : null}
      <div className="grid gap-4 md:grid-cols-2">
        {branch.connections.map((c) => (
          <ProviderCard
            key={c.provider}
            branch={branch}
            connection={c}
            canEnterKey={canEnterKey}
            strictAvailable={strictAvailable}
            primary={primaryCard === `${branch.branchId}:${c.provider}`}
          />
        ))}
      </div>
    </section>
  );
}

function ProviderCard({
  branch,
  connection: c,
  canEnterKey,
  strictAvailable,
  primary,
}: {
  branch: BranchIntegrations;
  connection: ConnectionView;
  canEnterKey: boolean;
  strictAvailable: boolean;
  /** Sahifadagi yagona asosiy tugma shu kartada (birinchi shoshilinch karta). */
  primary: boolean;
}) {
  const t = useTranslations("integrations");
  const qc = useQueryClient();
  const [dialog, setDialog] = useState<"key" | "disconnect" | null>(null);
  const [checking, setChecking] = useState(false);
  const [savingStrict, setSavingStrict] = useState(false);
  const st = statusOf(c);
  const name = t(`provider.${c.provider}`);
  const days = keyDays(c);
  const hasKey = c.status !== "NOT_CONNECTED";
  const keyExpired = isKeyExpired(c);
  // bugun tugagan (days = 0) ham — «Muddati oʻtgan», qizil
  const dTone = keyExpired ? "danger" : expiryTone(days);
  // muddat yaqin yoki tugagan — asosiy amal: kalitni almashtirish (sahifada faqat birinchi shunday kartada)
  const keyUrgent = primary && isKeyUrgent(c);

  async function check() {
    setChecking(true);
    try {
      await ensureCsrf();
      const r = await unwrap(
        api.POST("/api/integrations/{provider}/check", {
          params: { path: { provider: c.provider }, query: { branchId: branch.branchId } },
        }),
      );
      await qc.invalidateQueries({ queryKey: [QUERY_KEY] });
      if (r.status === "CONNECTED") toast({ tone: "success", title: t("checkOk", { name }) });
      else toast({ tone: "danger", title: t("checkFailed", { name }), description: r.lastError ?? undefined });
    } catch (e) {
      toast({ tone: "danger", title: t("checkFailed", { name }), description: describeError(e).message ?? undefined });
    } finally {
      setChecking(false);
    }
  }

  async function setStrict(enabled: boolean) {
    setSavingStrict(true);
    try {
      await ensureCsrf();
      await unwrap(
        api.PUT("/api/integrations/{provider}/strict-codes", {
          params: { path: { provider: c.provider } },
          body: { branchId: branch.branchId, enabled },
        }),
      );
      await qc.invalidateQueries({ queryKey: [QUERY_KEY] });
      toast({ tone: "success", title: enabled ? t("strictOn") : t("strictOff") });
    } catch (e) {
      toast({ tone: "danger", title: t("strictFailed"), description: describeError(e).message ?? undefined });
    } finally {
      setSavingStrict(false);
    }
  }

  return (
    <Card
      title={name}
      actions={
        <Badge tone={st.tone} icon={st.icon}>
          {t(`status.${st.key}`)}
        </Badge>
      }
    >
      <div className="flex flex-col gap-4">
        <p className="text-caption text-text-secondary">{t(`about.${c.provider}`)}</p>
        {c.available ? (
          <>
            <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-2 text-body">
              <dt className="text-text-secondary">{t("key")}</dt>
              <dd className="font-mono tabular-nums">
                {maskedKey(c.keyLast4) ?? <span className="font-sans text-text-secondary">{t("noKey")}</span>}
              </dd>
              <dt className="text-text-secondary">{t("expires")}</dt>
              <dd>
                {c.keyExpiresAt ? (
                  <span className="inline-flex flex-wrap items-center gap-2">
                    <span className="tabular-nums">{formatDate(new Date(c.keyExpiresAt))}</span>
                    {dTone && days !== null ? (
                      <Badge tone={dTone} icon={expiryIcon(dTone)}>
                        {keyExpired ? t("expired") : t("daysLeft", { days })}
                      </Badge>
                    ) : null}
                  </span>
                ) : (
                  <span className="text-text-secondary">{t("unknown")}</span>
                )}
              </dd>
              <dt className="text-text-secondary">{t("lastCheck")}</dt>
              <dd className="tabular-nums">
                {c.lastCheckedAt ? formatDateTime(new Date(c.lastCheckedAt)) : <span className="text-text-secondary">{t("never")}</span>}
              </dd>
              {c.connectedBy && c.connectedAt ? (
                <>
                  <dt className="text-text-secondary">{t("connectedBy")}</dt>
                  <dd>{t("connectedByValue", { name: c.connectedBy, date: formatDateTime(new Date(c.connectedAt)) })}</dd>
                </>
              ) : null}
            </dl>
            {c.keyExpiringSoon && !keyExpired && c.keyExpiresAt ? (
              <Alert tone="warning" icon={CalendarClock} title={t("expiringTitle", { date: formatDate(new Date(c.keyExpiresAt)) })}>
                {t("expiringText")}
              </Alert>
            ) : null}
            {keyExpired && c.status !== "ERROR" && c.keyExpiresAt ? (
              // server hali «Xato» ga oʻtkazmagan (masalan, bugun 07:10 dan oldin tugagan) — baribir ogohlantiramiz
              <Alert tone="danger" title={t("expiredTitle", { date: formatDate(new Date(c.keyExpiresAt)) })}>
                {t("expiredText")}
              </Alert>
            ) : null}
            {c.status === "ERROR" && c.lastError ? (
              <Alert tone="danger" title={t("lastErrorTitle")}>
                {c.lastError}
              </Alert>
            ) : null}
            {hasKey && c.provider === "ASL_BELGISI" && !keyExpired ? (
              <p className="text-caption text-text-secondary">{t("autoCheckNote")}</p>
            ) : null}
            {hasKey && c.provider === "ASL_BELGISI" ? (
              <Switch
                label={t("strictLabel")}
                // PDF tasdiqlanguncha yoqib boʻlmaydi (server ham rad etadi); avval yoqilgan boʻlsa — amal qilmaydi, oʻchirish mumkin
                description={strictAvailable ? t("strictHint") : c.strictCodes ? t("strictInactive") : t("strictUnavailable")}
                checked={c.strictCodes}
                disabled={savingStrict || (!strictAvailable && !c.strictCodes)}
                onChange={(v) => void setStrict(v)}
              />
            ) : null}
            <div className="flex flex-wrap gap-2">
              {hasKey ? (
                <>
                  <Button variant="secondary" icon={RefreshCw} loading={checking} onClick={() => void check()}>
                    {t("check")}
                  </Button>
                  <Button
                    variant={keyUrgent ? "primary" : "secondary"}
                    icon={KeyRound}
                    disabled={!canEnterKey}
                    onClick={() => setDialog("key")}
                  >
                    {t("replaceKey")}
                  </Button>
                  <Button variant="tertiary" icon={Unplug} onClick={() => setDialog("disconnect")}>
                    {t("disconnect")}
                  </Button>
                </>
              ) : (
                <Button variant="secondary" icon={PlugZap} disabled={!canEnterKey} onClick={() => setDialog("key")}>
                  {t("enterKey")}
                </Button>
              )}
            </div>
          </>
        ) : (
          <p className="text-body text-text-secondary">{t("comingSoonText")}</p>
        )}
      </div>
      {dialog === "key" ? <KeyDialog branch={branch} provider={c.provider} name={name} onClose={() => setDialog(null)} /> : null}
      {dialog === "disconnect" ? (
        <DisconnectDialog branch={branch} provider={c.provider} name={name} onClose={() => setDialog(null)} />
      ) : null}
    </Card>
  );
}

function KeyDialog({
  branch,
  provider,
  name,
  onClose,
}: {
  branch: BranchIntegrations;
  provider: Provider;
  name: string;
  onClose: () => void;
}) {
  const t = useTranslations("integrations");
  const qc = useQueryClient();
  const [key, setKey] = useState("");
  const [touched, setTouched] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const problem = keyProblem(key);
  const err = describeError(error);

  async function save() {
    setTouched(true);
    if (problem) return;
    setSaving(true);
    setError(null);
    try {
      await ensureCsrf();
      const r = await unwrap(
        api.PUT("/api/integrations/{provider}", {
          params: { path: { provider } },
          body: { branchId: branch.branchId, apiKey: key.trim() },
        }),
      );
      setKey("");
      await qc.invalidateQueries({ queryKey: [QUERY_KEY] });
      if (r.status === "CONNECTED") toast({ tone: "success", title: t("connected", { name }) });
      else toast({ tone: "warning", title: t("savedWithError", { name }), description: r.lastError ?? undefined });
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setSaving(false);
    }
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={t("keyDialogTitle", { name })}
      secondaryAction={{ label: t("back"), onClick: onClose }}
      primaryAction={{ label: t("saveAndCheck"), onClick: () => void save(), loading: saving }}
    >
      <div className="flex flex-col gap-4">
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        <p className="text-caption text-text-secondary">{t("keyDialogText", { branch: branch.branchName, tin: branch.tin })}</p>
        <TextField
          label={t("keyLabel")}
          variant="password"
          value={key}
          onChange={setKey}
          autoComplete="off"
          spellCheck={false}
          hint={t("keyHint")}
          error={touched && problem ? t(`keyProblem.${problem}`) : undefined}
        />
        <p className="inline-flex items-center gap-2 text-caption text-text-secondary">
          <ShieldCheck aria-hidden className="size-4 shrink-0" strokeWidth={1.5} />
          {t("keySafety")}
        </p>
      </div>
    </Modal>
  );
}

function DisconnectDialog({
  branch,
  provider,
  name,
  onClose,
}: {
  branch: BranchIntegrations;
  provider: Provider;
  name: string;
  onClose: () => void;
}) {
  const t = useTranslations("integrations");
  const qc = useQueryClient();
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const err = describeError(error);

  async function run() {
    setSaving(true);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(api.DELETE("/api/integrations/{provider}", { params: { path: { provider }, query: { branchId: branch.branchId } } }));
      await qc.invalidateQueries({ queryKey: [QUERY_KEY] });
      toast({ tone: "success", title: t("disconnected", { name }) });
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setSaving(false);
    }
  }

  return (
    <Modal
      open
      tone="danger"
      onClose={onClose}
      title={t("disconnectTitle", { name })}
      secondaryAction={{ label: t("back"), onClick: onClose }}
      primaryAction={{ label: t("disconnect"), onClick: () => void run(), loading: saving }}
    >
      <div className="flex flex-col gap-3">
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        <p className="text-body">{t("disconnectText", { branch: branch.branchName })}</p>
      </div>
    </Modal>
  );
}
