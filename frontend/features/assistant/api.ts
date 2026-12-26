import { useMutation } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";

/** Serverdagi chegara bilan bir xil (Assistant.MAX_QUESTION). */
export const MAX_QUESTION = 500;

/** YAI: POST /api/assistant/ask — xodim, rol va kompaniya serverda sessiyadan; savoldagi raqamlar serverda yashiriladi. */
export function useAsk() {
  return useMutation({
    mutationFn: async (v: { question: string; page: string }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/assistant/ask", { body: { question: v.question, page: v.page } }));
    },
  });
}

/** «Yordam berdi» belgisi (egasi uchun statistika). */
export function useHelpful() {
  return useMutation({
    mutationFn: async (v: { id: number; helpful: boolean }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/assistant/{id}/helpful", { params: { path: { id: v.id } }, body: { helpful: v.helpful } }));
    },
  });
}

/** Savol uchun tavsiyalar: sahifa boʻyicha (kalitlar `shell.help.suggest.<guruh>`), boʻlmasa — umumiy. */
export function suggestionGroup(pathname: string): "orders" | "cash" | "stock" | "default" {
  if (pathname.startsWith("/orders")) return "orders";
  if (pathname.startsWith("/cash")) return "cash";
  if (pathname.startsWith("/stock") || pathname.startsWith("/receipts")) return "stock";
  return "default";
}
