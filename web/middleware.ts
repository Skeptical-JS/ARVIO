import { NextResponse, type NextRequest } from "next/server";
import { loginPage } from "@/lib/server/loginPage";
import { isFunnelRequest, passwordHash, readSiteCookie, verifySiteCookie } from "@/lib/server/siteAuth";

// With ARVIO_PASSWORD_HASH set, a self-hosted server shows nothing but the login page until the
// visitor signs in. Everything is behind it unless listed here: /api/login itself, and the
// account and remote-control APIs, which check a session token on every call.
export const config = {
  runtime: "nodejs",
  matcher: ["/((?!api/login$|api/account/|api/remote/).*)"]
};

// Fetched without cookies by browsers (manifest, icons) or by the container health check.
const PUBLIC_FILES = new Set([
  "/version.json", "/manifest.webmanifest", "/favicon.ico", "/favicon-32.png",
  "/apple-touch-icon.png", "/apple-touch-icon-v3.png", "/apple-touch-icon-precomposed.png",
  "/arvio-icon-192.png", "/arvio-icon-512.png", "/arvio-icon-maskable-192.png", "/arvio-icon-maskable-512.png"
]);

const headers = { "cache-control": "no-store", "x-content-type-options": "nosniff" };

export function middleware(request: NextRequest) {
  if (process.env.NEXT_PUBLIC_SELF_HOSTED !== "true") return NextResponse.next();
  const hash = passwordHash();
  if (!hash) {
    // Published with Tailscale Funnel before a password was set: keep the internet out.
    return isFunnelRequest(request.headers)
      ? new NextResponse("This ARVIO server has no password set, so it does not answer requests from the internet.\n", { status: 403, headers })
      : NextResponse.next();
  }
  if (PUBLIC_FILES.has(request.nextUrl.pathname)) return NextResponse.next();
  if (verifySiteCookie(readSiteCookie(request.headers), hash)) return NextResponse.next();

  const wantsPage = request.method === "GET" && (request.headers.get("accept") ?? "").includes("text/html");
  if (!wantsPage) return NextResponse.json({ error: "login_required" }, { status: 401, headers });
  const notice = request.nextUrl.searchParams.get("login");
  return new NextResponse(loginPage(notice === "failed" || notice === "limited" ? notice : null), {
    status: 401,
    headers: {
      ...headers,
      "content-type": "text/html; charset=utf-8",
      "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
      "referrer-policy": "same-origin"
    }
  });
}
