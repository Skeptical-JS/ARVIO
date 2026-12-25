import { isHttps, siteCookieHeader } from "@/lib/server/siteAuth";

export const dynamic = "force-dynamic";
export const runtime = "nodejs";

export function POST(request: Request) {
  return new Response(null, {
    status: 204,
    headers: { "set-cookie": siteCookieHeader("", isHttps(request)), "cache-control": "no-store" }
  });
}
