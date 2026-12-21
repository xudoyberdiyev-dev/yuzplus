import { apkRedirect } from "@/features/mobile-app/apk-route";

/** XH-7: barqaror reliz APK — oʻz serverimiz orqali. */
export async function GET() {
  return apkRedirect("stable");
}
