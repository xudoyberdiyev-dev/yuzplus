"use client";

import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { PLATFORM_AUDIT_KEY } from "./api";
import type { SupportChannel, SupportPriority, SupportSegment, SupportStatus } from "./support";

/** SA5-1: «Qoʻllab-quvvatlash» API (platforma tomoni). */
export type SupportTicketList = components["schemas"]["SupportTicketList"];
export type SupportTicketRow = components["schemas"]["SupportTicketRow"];
export type SupportTicketDetail = components["schemas"]["SupportTicketDetail"];
export type SupportMessage = components["schemas"]["SupportMessage"];
export type SupportStaff = components["schemas"]["SupportStaff"];
export type NewSupportTicket = components["schemas"]["NewSupportTicket"];

export interface SupportFilter {
  segment: SupportSegment;
  status?: SupportStatus;
  priority?: SupportPriority;
  channel?: SupportChannel;
  q?: string;
}

export const PLATFORM_SUPPORT_KEY = ["platform", "support"] as const;
export const supportListKey = (f: SupportFilter) => ["platform", "support", "list", f] as const;
export const supportTicketKey = (id: number) => ["platform", "support", "ticket", id] as const;

const retry = (count: number, e: unknown) => !(e instanceof ApiError && e.isClientError) && count < 2;

export function useSupportTickets(f: SupportFilter, enabled: boolean) {
  return useQuery({
    queryKey: supportListKey(f),
    queryFn: () =>
      unwrap(
        api.GET("/api/platform/support/tickets", {
          params: { query: { segment: f.segment, status: f.status, priority: f.priority, channel: f.channel, q: f.q || undefined } },
        }),
      ),
    enabled,
    retry,
    placeholderData: keepPreviousData,
    refetchInterval: 60_000,
  });
}

export function useSupportTicket(id: number | null) {
  return useQuery({
    queryKey: supportTicketKey(id ?? 0),
    queryFn: () => unwrap(api.GET("/api/platform/support/tickets/{id}", { params: { path: { id: id ?? 0 } } })),
    enabled: id != null,
    retry,
  });
}

export function useSupportStaff(enabled: boolean) {
  return useQuery({
    queryKey: ["platform", "support", "staff"] as const,
    queryFn: () => unwrap(api.GET("/api/platform/support/staff")),
    enabled,
    staleTime: 5 * 60_000,
  });
}

function useRefresh() {
  const qc = useQueryClient();
  return () => {
    void qc.invalidateQueries({ queryKey: PLATFORM_SUPPORT_KEY });
    void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
  };
}

export function useSupportReply(id: number) {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async (body: { body: string; note: boolean; next?: SupportStatus }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/support/tickets/{id}/messages", { params: { path: { id } }, body }));
    },
    onSuccess: refresh,
  });
}

export function useSupportStatus(id: number) {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async (body: { status: SupportStatus; version: number }) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/platform/support/tickets/{id}/status", { params: { path: { id } }, body }));
    },
    onSettled: refresh,
  });
}

export function useSupportAssign(id: number) {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async (body: { assigneeId: number | null; version: number }) => {
      await ensureCsrf();
      // null — masʼulsiz (maydon yuborilmaydi)
      const payload = { version: body.version, ...(body.assigneeId == null ? {} : { assigneeId: body.assigneeId }) };
      return unwrap(api.PUT("/api/platform/support/tickets/{id}/assignee", { params: { path: { id } }, body: payload }));
    },
    onSettled: refresh,
  });
}

export function useSupportCreate() {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async (body: NewSupportTicket) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/support/tickets", { body }));
    },
    onSuccess: refresh,
  });
}
