import { apkRedirect } from "@/features/mobile-app/apk-route";

/** XH-7: sinov (develop) relizi APK — oʻz serverimiz orqali. */
export async function GET() {
  return apkRedirect("dev");
}
