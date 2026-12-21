import { describe, expect, it, vi } from "vitest";
import { resolveApkUrl } from "./apk-source";

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

describe("XH-7 resolveApkUrl", () => {
  it("token boʻlmasa — ochiq Releases sahifasi", async () => {
    const f = vi.fn();
    expect(await resolveApkUrl("stable", {}, f)).toBe("https://github.com/xudoyberdiyev-dev/yuzplus/releases/latest");
    expect(await resolveApkUrl("dev", { APK_GITHUB_REPO: "a/b" }, f)).toBe("https://github.com/a/b/releases/tag/haydovchi-dev");
    expect(f).not.toHaveBeenCalled();
  });

  it("aniq manzil berilsa — oʻsha, GitHub’ga murojaat yoʻq", async () => {
    const f = vi.fn();
    const env = { APK_DOWNLOAD_URL: "https://cdn.example/a.apk", APK_GITHUB_TOKEN: "t" };
    expect(await resolveApkUrl("stable", env, f)).toBe("https://cdn.example/a.apk");
    expect(f).not.toHaveBeenCalled();
  });

  it("token bilan — reliz faylining imzolangan havolasi (token javobga chiqmaydi)", async () => {
    const f = vi
      .fn()
      .mockResolvedValueOnce(
        json({
          assets: [
            { name: "notes.txt", url: "https://api.github.com/x/1" },
            { name: "100plus-haydovchi.apk", url: "https://api.github.com/x/2" },
          ],
        }),
      )
      .mockResolvedValueOnce(new Response(null, { status: 302, headers: { Location: "https://objects.githubusercontent.com/s?sig=1" } }));
    const url = await resolveApkUrl("dev", { APK_GITHUB_TOKEN: "secret" }, f);
    expect(url).toBe("https://objects.githubusercontent.com/s?sig=1");
    expect(url).not.toContain("secret");
    expect(f.mock.calls[0][0]).toBe("https://api.github.com/repos/xudoyberdiyev-dev/yuzplus/releases/tags/haydovchi-dev");
    expect(f.mock.calls[1][0]).toBe("https://api.github.com/x/2");
    expect(f.mock.calls[1][1].redirect).toBe("manual");
  });

  it("reliz yoki .apk yoʻq, tarmoq xatosi — null", async () => {
    expect(await resolveApkUrl("stable", { APK_GITHUB_TOKEN: "t" }, vi.fn().mockResolvedValue(json({}, 404)))).toBeNull();
    expect(await resolveApkUrl("stable", { APK_GITHUB_TOKEN: "t" }, vi.fn().mockResolvedValue(json({ assets: [] })))).toBeNull();
    expect(await resolveApkUrl("stable", { APK_GITHUB_TOKEN: "t" }, vi.fn().mockRejectedValue(new Error("net")))).toBeNull();
  });
});
