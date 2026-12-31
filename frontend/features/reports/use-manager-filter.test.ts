import { act, renderHook } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { keepManager, NO_MANAGER } from "./manager-filter";
import { useState } from "react";
import { useManagerScope } from "./use-manager-filter";

type M = { id: number; name: string };
const A: M[] = [
  { id: 3, name: "Aliyev" },
  { id: 7, name: "Karimova" },
];
const B: M[] = [{ id: 7, name: "Karimova" }];
const C: M[] = [{ id: 9, name: "Toshmatov" }];

/** Sahifadagi kabi: tanlov holati + doira tekshiruvi. */
function useManagerFilter(scope: string, list: M[] | undefined) {
  const [manager, setManager] = useState<string | null>(null);
  const managers = useManagerScope(scope, list, manager, setManager);
  return { manager, setManager, managers };
}

describe("V2-M2 menejer tanlovi doira almashganda", () => {
  it("keepManager: yangi roʻyxatda bor — qoladi, yoʻq — tozalanadi; «Masʼuli yoʻq» va roʻyxat kelmagan — oʻzgarmaydi", () => {
    expect(keepManager("7", B)).toBe("7");
    expect(keepManager("3", B)).toBeNull();
    expect(keepManager(NO_MANAGER, C)).toBe(NO_MANAGER);
    expect(keepManager("3", undefined)).toBe("3");
    expect(keepManager("3", null)).toBe("3");
    expect(keepManager(null, A)).toBeNull();
  });

  it("filial almashganda: tanlangan menejer yangi filialda boʻlmasa tozalanadi, eski filial roʻyxati koʻrsatilmaydi", () => {
    const { result, rerender } = renderHook(({ scope, list }: { scope: string; list: M[] | undefined }) => useManagerFilter(scope, list), {
      initialProps: { scope: "1", list: A as M[] | undefined },
    });
    act(() => result.current.setManager("3"));
    expect(result.current.manager).toBe("3");
    expect(result.current.managers).toBe(A);
    // Yangi filial: javob hali kelmagan — eski roʻyxat tashlanadi, tanlov hozircha turadi
    rerender({ scope: "2", list: undefined });
    expect(result.current.managers).toBeUndefined();
    expect(result.current.manager).toBe("3");
    // Javob keldi — bu filialda «3» yoʻq → tozalanadi
    rerender({ scope: "2", list: C });
    expect(result.current.manager).toBeNull();
    expect(result.current.managers).toBe(C);
  });

  it("yangi filialda ham shu menejer boʻlsa — tanlov qoladi; «Masʼuli yoʻq» ham qoladi", () => {
    const { result, rerender } = renderHook(({ scope, list }: { scope: string; list: M[] | undefined }) => useManagerFilter(scope, list), {
      initialProps: { scope: "1", list: A as M[] | undefined },
    });
    act(() => result.current.setManager("7"));
    rerender({ scope: "2", list: B });
    expect(result.current.manager).toBe("7");
    act(() => result.current.setManager(NO_MANAGER));
    rerender({ scope: "3", list: C });
    expect(result.current.manager).toBe(NO_MANAGER);
  });
});
