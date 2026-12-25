import { checkPassword, isHttps, issueSiteCookie, passwordHash, readLimitedText, siteCookieHeader } from "@/lib/server/siteAuth";

// Where the login page (lib/server/loginPage.ts) posts its form.
export const dynamic = "force-dynamic";
export const runtime = "nodejs";

const MAX_BODY_BYTES = 8 * 1024;

// A relative Location: behind a reverse proxy request.url is not the address the browser uses.
const redirect = (location: string, extra: Record<string, string> = {}) =>
  new Response(null, { status: 303, headers: { location, "cache-control": "no-store", ...extra } });

export async function POST(request: Request) {
  const hash = passwordHash();
  if (!hash) return redirect("/");
  const text = await readLimitedText(request, MAX_BODY_BYTES);
  if (text === null) return new Response(null, { status: 413 });
  const password = new URLSearchParams(text).get("password");
  const result = await checkPassword(request.headers, password, hash);
  if (!result.ok) return redirect(result.retryAfter ? "/?login=limited" : "/?login=failed");
  return redirect("/", { "set-cookie": siteCookieHeader(issueSiteCookie(hash), isHttps(request)) });
}
