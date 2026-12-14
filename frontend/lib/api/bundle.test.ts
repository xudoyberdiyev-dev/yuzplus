import { describe, expect, it, vi } from "vitest";
import { BUNDLE_WINDOW_MS, makeBundle } from "./bundle";

interface P {
  mine: string | null;
  queue: number[];
}

describe("makeBundle (TZ5-3)", () => {
  it("bitta yigʻma barcha qismlarga yetadi; har qism bir marta, keyingisi oʻz endpointi", async () => {
    const load = vi.fn(async (): Promise<P> => ({ mine: null, queue: [1, 2] }));
    const b = makeBundle(load);
    const own = vi.fn(async () => "own");
    const [mine, queue] = await Promise.all([b.take("mine", own), b.take("queue", async () => [9])]);
    expect(load).toHaveBeenCalledTimes(1);
    expect(mine).toBeNull(); // null ham javob — oʻz endpointi chaqirilmaydi
    expect(queue).toEqual([1, 2]);
    expect(own).not.toHaveBeenCalled();
    expect(await b.take("mine", own)).toBe("own");
  });

  it("yigʻma xatosi yoki oyna tugashi — oʻz endpointi; reset — yangi yigʻma", async () => {
    let t = 0;
    const load = vi.fn(async (): Promise<P> => {
      throw new Error("x");
    });
    const b = makeBundle(load, () => t);
    expect(await b.take("queue", async () => [7])).toEqual([7]);
    t = BUNDLE_WINDOW_MS + 1;
    expect(await b.take("mine", async () => "own")).toBe("own");
    expect(load).toHaveBeenCalledTimes(1);
    b.reset();
    await b.take("mine", async () => "own");
    expect(load).toHaveBeenCalledTimes(2);
  });
});
