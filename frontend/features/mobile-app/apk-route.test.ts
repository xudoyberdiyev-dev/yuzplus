import { afterEach, describe, expect, it, vi } from "vitest";

vi.mock("next/server", () => ({ connection: () => Promise.resolve() }));

const { apkRedirect } = await import("./apk-route");

describe("/app/apk keshi", () => {
  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it("yoʻnaltirish hech qayerda keshlanmaydi — yangi APK darhol beriladi", async () => {
    vi.stubEnv("APK_DOWNLOAD_URL", "https://cdn.example/100plus-haydovchi.apk");
    const res = await apkRedirect("stable");
    expect(res.status).toBe(302);
    expect(res.headers.get("Location")).toBe("https://cdn.example/100plus-haydovchi.apk");
    expect(res.headers.get("Cache-Control")).toBe("no-store, no-cache, must-revalidate, max-age=0");
    expect(res.headers.get("CDN-Cache-Control")).toBe("no-store");
    expect(res.headers.get("Pragma")).toBe("no-cache");
    expect(res.headers.get("Expires")).toBe("0");
  });

  it("fayl topilmasa ham 503 keshlanmaydi", async () => {
    vi.stubEnv("APK_DEV_DOWNLOAD_URL", "");
    vi.stubEnv("APK_GITHUB_TOKEN", "t");
    vi.stubGlobal("fetch", () => Promise.resolve(new Response("{}", { status: 404 })));
    const res = await apkRedirect("dev");
    expect(res.status).toBe(503);
    expect(res.headers.get("Cache-Control")).toContain("no-store");
    expect(res.headers.get("CDN-Cache-Control")).toBe("no-store");
    vi.unstubAllGlobals();
  });
});
