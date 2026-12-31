import { NextResponse, type NextRequest } from "next/server";

/** Spring Session cookie nomi (backend: SecurityConfig.SESSION_COOKIE). */
export const SESSION_COOKIE = "YUZPLUS_SESSION";

// TVM: televizor ekrani — sessiyasiz, «ekran kaliti» bilan (havolaning # qismida)
const PUBLIC_PATHS = ["/login", "/support-session", "/ui-kit", "/app", "/tv", "/admin/login", "/admin/invite", "/admin/reset"];

/**
 * Optimistik tekshiruv: sessiya cookie'si boʻlmasa — login sahifasiga.
 * Haqiqiy tekshiruv backendda (har API 401); muddati oʻtgan cookie'ni AuthGate ushlaydi.
 */
export function proxy(request: NextRequest) {
  const { pathname, search } = request.nextUrl;
  if (PUBLIC_PATHS.some((p) => pathname === p || pathname.startsWith(`${p}/`))) return NextResponse.next();
  if (request.cookies.has(SESSION_COOKIE)) return NextResponse.next();
  const url = request.nextUrl.clone();
  // Super admin paneli — oʻz kirish sahifasiga (kompaniya kirishiga emas).
  if (pathname === "/admin" || pathname.startsWith("/admin/")) {
    url.pathname = "/admin/login";
    url.search = "";
    return NextResponse.redirect(url);
  }
  url.pathname = "/login";
  url.search = pathname === "/" ? "" : `?next=${encodeURIComponent(pathname + search)}`;
  return NextResponse.redirect(url);
}

export const config = {
  // API (backendga proksi), Next ichki fayllari va statik fayllar tekshirilmaydi.
  matcher: ["/((?!api|_next/static|_next/image|favicon.ico|.*\\.[a-zA-Z0-9]+$).*)"],
};
