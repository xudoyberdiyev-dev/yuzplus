/**
 * XH-7: «100+ Haydovchi» APK ni qayerdan berish (faqat serverda).
 * 1) `APK_DOWNLOAD_URL` / `APK_DEV_DOWNLOAD_URL` berilgan boʻlsa — oʻsha manzil (oʻz fayl serverimiz va h.k.).
 * 2) `APK_GITHUB_TOKEN` (faqat oʻqish huquqli token) berilgan boʻlsa — yopiq repo relizidagi .apk uchun GitHub
 *    bergan qisqa muddatli imzolangan havola (fayl Vercel orqali oqib oʻtmaydi, token brauzerga chiqmaydi).
 * 3) Aks holda — ochiq repo Releases sahifasi (hozirgi holat).
 */
export type ApkChannel = "stable" | "dev";

type Env = Partial<Record<string, string | undefined>>;
type FetchFn = (input: string, init?: RequestInit) => Promise<Response>;

const DEV_TAG = "haydovchi-dev";

export function repoOf(env: Env): string {
  return env.APK_GITHUB_REPO || "xudoyberdiyev-dev/yuzplus";
}

export function publicReleaseUrl(channel: ApkChannel, env: Env): string {
  const base = `https://github.com/${repoOf(env)}/releases`;
  return channel === "stable" ? `${base}/latest` : `${base}/tag/${DEV_TAG}`;
}

/** APK manzili yoki `null` (reliz/fayl topilmadi yoki GitHub javob bermadi). */
export async function resolveApkUrl(channel: ApkChannel, env: Env, fetchFn: FetchFn = fetch): Promise<string | null> {
  const override = channel === "stable" ? env.APK_DOWNLOAD_URL : env.APK_DEV_DOWNLOAD_URL;
  if (override) return override;

  const token = env.APK_GITHUB_TOKEN;
  if (!token) return publicReleaseUrl(channel, env);

  const headers = {
    Authorization: `Bearer ${token}`,
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "yuzplus-apk",
  };
  const release = channel === "stable" ? "latest" : `tags/${DEV_TAG}`;
  try {
    const res = await fetchFn(`https://api.github.com/repos/${repoOf(env)}/releases/${release}`, {
      headers: { ...headers, Accept: "application/vnd.github+json" },
      cache: "no-store",
    });
    if (!res.ok) return null;
    const body = (await res.json()) as { assets?: { name?: string; url?: string }[] };
    const asset = body.assets?.find((a) => a.name?.endsWith(".apk") && a.url);
    if (!asset?.url) return null;
    // Yopiq repo fayli: API 302 bilan qisqa muddatli imzolangan manzilga yoʻnaltiradi — shuni olamiz
    const file = await fetchFn(asset.url, {
      headers: { ...headers, Accept: "application/octet-stream" },
      redirect: "manual",
      cache: "no-store",
    });
    const location = file.headers.get("location");
    return file.status >= 300 && file.status < 400 && location ? location : null;
  } catch {
    return null;
  }
}
