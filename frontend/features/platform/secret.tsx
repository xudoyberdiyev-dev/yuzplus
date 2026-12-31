"use client";

import { Copy } from "lucide-react";
import { useState } from "react";
import { Button } from "@/components/ui/button";

/** Bir marta koʻrsatiladigan maxfiy qiymat (parol, havola, kodlar) — nusxa olish tugmasi bilan. */
export function Secret({ label, value, copyLabel, copiedLabel }: { label: string; value: string; copyLabel: string; copiedLabel: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="flex flex-col gap-[6px]">
      <span className="text-table font-medium text-text-secondary">{label}</span>
      <div className="flex items-center gap-[8px]">
        <code data-sensitive="" className="flex-1 rounded-card bg-table-header px-[12px] py-[8px] font-mono text-mono break-all">
          {value}
        </code>
        <Button
          type="button"
          variant="secondary"
          size="sm"
          icon={Copy}
          onClick={() => {
            void navigator.clipboard?.writeText(value).then(() => setCopied(true));
          }}
        >
          {copied ? copiedLabel : copyLabel}
        </Button>
      </div>
    </div>
  );
}
