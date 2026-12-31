import { MutationCache, QueryCache, QueryClient } from "@tanstack/react-query";
import { ApiError, type MaintenanceInfo } from "./errors";

const MAX_RETRIES = 2;

/** SA6-5: texnik ishlar holati (har qanday soʻrovdagi 503 `maintenance.active` dan) — AuthGate shuni koʻrib J sahifasini chiqaradi. */
export const MAINTENANCE_KEY = ["maintenance"] as const;

export function shouldRetry(failureCount: number, error: unknown): boolean {
  if (error instanceof ApiError && (error.isClientError || error.maintenance)) return false;
  return failureCount < MAX_RETRIES;
}

/** Xato texnik ishlarni bildirsa — global holatga yoziladi (kirib turgan foydalanuvchi ham darhol koʻradi). */
export function rememberMaintenance(client: QueryClient, error: unknown): void {
  if (error instanceof ApiError && error.maintenance) client.setQueryData<MaintenanceInfo | null>(MAINTENANCE_KEY, error.maintenance);
}

/** Muvaffaqiyatli soʻrov — server ishlayapti: eski texnik ishlar holati tozalanadi (aks holda J sahifasi qolib ketadi). */
export function clearMaintenance(client: QueryClient): void {
  if (client.getQueryData(MAINTENANCE_KEY)) client.setQueryData<MaintenanceInfo | null>(MAINTENANCE_KEY, null);
}

export function makeQueryClient(): QueryClient {
  const client: QueryClient = new QueryClient({
    queryCache: new QueryCache({
      onError: (error) => rememberMaintenance(client, error),
      onSuccess: () => clearMaintenance(client),
    }),
    mutationCache: new MutationCache({
      onError: (error) => rememberMaintenance(client, error),
      onSuccess: () => clearMaintenance(client),
    }),
    defaultOptions: {
      queries: {
        staleTime: 30_000,
        retry: shouldRetry,
        refetchOnWindowFocus: true,
      },
      mutations: {
        retry: false,
      },
    },
  });
  return client;
}
