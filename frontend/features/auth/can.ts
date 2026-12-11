"use client";

import { useMe } from "./session";

/**
 * Ruxsat kaliti bor-yoʻqligi (1.3: 132 kalit, `docs/notes/T12-topshirish.md` §7). Frontend faqat koʻrinishni boshqaradi —
 * yakuniy tekshiruv serverda.
 */
export function can(me: { permissions: string[] } | undefined, key: string): boolean {
  return Boolean(me?.permissions.includes(key));
}

export function canAny(me: { permissions: string[] } | undefined, keys: string[]): boolean {
  return keys.some((k) => can(me, k));
}

export function useCan(): (key: string) => boolean {
  const me = useMe();
  return (key: string) => can(me.data, key);
}

/** Audit 04.12 №2: hujjat sahifasini ochish uchun API ruxsati (havola faqat ochiladigan boʻlsa koʻrsatiladi). */
const LINK_PERMISSIONS: [prefix: string, keys: string[]][] = [
  ["/orders", ["orders.view", "approvals.view"]],
  ["/receipts", ["receipt.view"]],
  ["/expected-receipts", ["kk.view", "kk.create", "kk.approve"]],
  ["/supplier-returns", ["qy.view", "qy.create", "qy.approve"]],
  ["/payments", ["payments.view"]],
  ["/customers", ["clients.view"]],
  ["/suppliers", ["suppliers.view"]],
];

export function canOpen(me: { permissions: string[] } | undefined, href: string | null | undefined): boolean {
  if (!href) return false;
  const path = href.split("?")[0];
  const rule = LINK_PERMISSIONS.find(([p]) => path === p || path.startsWith(`${p}/`));
  return rule ? canAny(me, rule[1]) : true;
}
