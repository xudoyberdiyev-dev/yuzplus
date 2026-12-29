/**
 * Mutatsiya darajasidagi natija callback’lari (`useMutation({ onSuccess })`). Chaqiruv darajasidagilardan
 * (`mutate(v, { onSuccess })`) farqi: ular keyingi `mutate` yoki `reset()` da va komponent yopilganda ham bekor boʻlmaydi —
 * muhim natija (masalan, «Parol almashtirildi») doim koʻrinadi.
 */
export type MutationHandlers<TVariables, TData = void> = {
  onSuccess?: (data: TData, variables: TVariables) => unknown;
  onError?: (error: Error, variables: TVariables) => unknown;
  onSettled?: () => unknown;
};
