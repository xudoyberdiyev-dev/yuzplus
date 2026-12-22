"use client";

import { Lock } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Card } from "@/components/ui/card";
import { Icon } from "@/components/ui/icon";
import { Consequences, Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/selection-controls";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import type { ModuleKey } from "@/features/auth/use-feature";
import { ApiError } from "@/lib/api/client";
import {
  isKnownModule,
  MODULE_KEYS,
  TERMS,
  type TermValue,
  useCompanyModules,
  useCompanyTerm,
  useSetCompanyModule,
  useSetCompanyTerm,
} from "./api";

/**
 * KS1: kompaniya kartasidagi «Modullar» (dizayn `design/kop-sohalilik/`): umumiy yadro — doim; har modul alohida yoqiladi/oʻchiriladi.
 * Oʻchirilgan modulning maʼlumoti oʻchmaydi — faqat yashiriladi. «Tez orada» modullar yoqilmaydi.
 * KS1-2: oʻchirishdan oldin tasdiq oynasi — nima yopilishi va maʼlumot saqlanishi aytiladi.
 * SA2-4: `companies.modules` ruxsati boʻlmasa — faqat koʻrish (kalitlar oʻchiq; tekshiruv serverda ham).
 */
export function ModulesCard({ companyId, canEdit = true }: { companyId: number; canEdit?: boolean }) {
  const t = useTranslations("platform");
  const q = useCompanyModules(companyId, true);
  const set = useSetCompanyModule();
  const [offKey, setOffKey] = useState<ModuleKey | null>(null);
  const term = useCompanyTerm(companyId, true);
  const setTerm = useSetCompanyTerm();

  function changeTerm(value: string | null) {
    const next = value === "auto" || value === null ? null : (value as TermValue);
    setTerm.mutate(
      { id: companyId, term: next },
      {
        onSuccess: () => toast({ tone: "success", title: t("termSaved") }),
        onError: (e) => toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("modulesError") }),
      },
    );
  }
  const rows = (q.data ?? [])
    .filter((r) => isKnownModule(r.key))
    .sort((a, b) => MODULE_KEYS.indexOf(a.key as ModuleKey) - MODULE_KEYS.indexOf(b.key as ModuleKey));

  function change(key: string, enabled: boolean) {
    set.mutate(
      { id: companyId, key, enabled },
      {
        onSuccess: () => {
          setOffKey(null);
          toast({ tone: "success", title: enabled ? t("moduleOn") : t("moduleOff") });
        },
        onError: (e) => toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("modulesError") }),
      },
    );
  }

  return (
    <Card title={t("modules")}>
      <p className="mb-[12px] text-caption text-text-secondary">{t("modulesHint")}</p>
      <div className="flex items-start justify-between gap-[12px] border-b border-border pb-[12px]">
        <div className="flex flex-col gap-[2px]">
          <span className="text-body text-text-primary">{t("moduleCore")}</span>
          <span className="text-caption text-text-secondary">{t("moduleCoreText")}</span>
        </div>
        <span className="inline-flex items-center gap-[4px] text-caption text-text-secondary">
          <Icon icon={Lock} size={14} />
          {t("moduleAlways")}
        </span>
      </div>
      {q.isPending ? (
        <div className="flex flex-col gap-[10px] pt-[12px]" aria-busy>
          <Skeleton className="h-[36px] w-full" />
          <Skeleton className="h-[36px] w-full" />
          <Skeleton className="h-[36px] w-full" />
        </div>
      ) : q.isError ? (
        <ErrorState title={t("modulesError")} error={q.error} onRetry={() => void q.refetch()} />
      ) : (
        <ul className="flex flex-col">
          {rows.map((r) => {
            const key = r.key as ModuleKey;
            return (
              <li key={r.key} className="border-b border-border py-[8px] last:border-b-0" data-testid={`module-${r.key}`}>
                <Switch
                  label={t(`m_${key}`)}
                  description={
                    !r.available
                      ? `${t(`m_${key}_d`)} · ${t("moduleSoon")}`
                      : !r.inTariff
                        ? `${t(`m_${key}_d`)} · ${t("moduleNotInTariff")}`
                        : t(`m_${key}_d`)
                  }
                  checked={r.enabled}
                  disabled={!canEdit || !r.available || (!r.inTariff && !r.enabled) || (set.isPending && set.variables?.key === r.key)}
                  onChange={(v) => (v ? change(r.key, true) : setOffKey(key))}
                />
              </li>
            );
          })}
        </ul>
      )}
      {term.data ? (
        <div className="mt-[12px] border-t border-border pt-[12px]" data-testid="company-term">
          <Select
            label={t("term")}
            hint={t("termHint", { effective: t(`term_${term.data.effective}`) })}
            options={[{ value: "auto", label: t("termAuto") }, ...TERMS.map((v) => ({ value: v, label: t(`term_${v}`) }))]}
            value={term.data.term ?? "auto"}
            onChange={changeTerm}
            disabled={!canEdit || setTerm.isPending}
          />
        </div>
      ) : null}
      {offKey && (
        <Modal
          open
          tone="danger"
          size="sm"
          onClose={() => setOffKey(null)}
          title={t("moduleOffTitle", { name: t(`m_${offKey}`) })}
          primaryAction={{ label: t("moduleOffConfirm"), onClick: () => change(offKey, false), loading: set.isPending }}
        >
          <Consequences items={[t("moduleOffHidden"), t("moduleOffData"), t("moduleOffBack")]} />
        </Modal>
      )}
    </Card>
  );
}
