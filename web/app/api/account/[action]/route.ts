import { NextRequest, NextResponse } from "next/server";
import { accountStore, trustedSyncEnabled } from "@/lib/server/accountSync/store";
import { checkPassword, isFunnelRequest, passwordHash, readLimitedText, readSiteCookie, verifySiteCookie } from "@/lib/server/siteAuth";
import { normalizeProgressOperation } from "@/lib/server/accountSync/vendor/syncMerge";

// The ARVIO Cloud account API (auth-login, account-sync-*), served by a
// self-hosted server for the one household account every trusted device shares.
export const dynamic = "force-dynamic";
export const runtime = "nodejs";

const MAX_DOCUMENT_BYTES = 16 * 1024 * 1024;
const MAX_PROGRESS_BYTES = 16 * 1024;
const MAX_LOGIN_BYTES = 8 * 1024;
const headers = { "cache-control": "no-store", "x-content-type-options": "nosniff" };

const reply = (status: number, body: unknown) => NextResponse.json(body, { status, headers });

function bearer(request: NextRequest) {
  const match = (request.headers.get("authorization") ?? "").match(/^Bearer\s+(.+)$/i);
  return match ? match[1].trim() : "";
}

async function readBody(request: NextRequest, limit: number): Promise<Record<string, unknown> | "too_large" | null> {
  const text = await readLimitedText(request, limit);
  if (text === null) return "too_large";
  if (!text.trim()) return {};
  try {
    const body = JSON.parse(text) as unknown;
    return body && typeof body === "object" && !Array.isArray(body) ? body as Record<string, unknown> : null;
  } catch {
    return null;
  }
}

/** A session for the password (the Android app sends it) or for a browser that is past the login page. */
async function login(request: NextRequest) {
  const hash = passwordHash();
  if (!hash) {
    // No password: the private network is the access control, so never answer the internet.
    if (isFunnelRequest(request.headers)) return reply(403, { error: "password_not_configured" });
    return reply(200, await accountStore().issueSession());
  }
  const body = await readBody(request, MAX_LOGIN_BYTES);
  if (body === "too_large") return reply(413, { error: "payload_too_large" });
  const password = body?.password;
  if (typeof password !== "string" || !password) {
    return verifySiteCookie(readSiteCookie(request.headers), hash)
      ? reply(200, await accountStore().issueSession())
      : reply(401, { error: "password_required" });
  }
  const result = await checkPassword(request.headers, password, hash);
  if (result.ok) return reply(200, await accountStore().issueSession());
  return result.retryAfter
    ? NextResponse.json({ error: "too_many_attempts" }, { status: 429, headers: { ...headers, "retry-after": String(result.retryAfter) } })
    : reply(401, { error: "invalid_password" });
}

async function handle(request: NextRequest, action: string) {
  if (!trustedSyncEnabled()) return reply(404, { error: "not_found" });
  const store = accountStore();
  const method = request.method;

  if (action === "auth-login" && method === "POST") return login(request);
  if (action === "auth-refresh" && method === "POST") {
    const body = await readBody(request, 16_384);
    const token = body && typeof body === "object" && typeof body.refresh_token === "string" ? body.refresh_token : "";
    if (!token || !await store.verify(token, "refresh")) return reply(401, { error: "invalid_refresh_token" });
    return reply(200, await store.issueSession());
  }

  if (action === "account-sync-progress" && method === "POST") {
    const body = await readBody(request, MAX_PROGRESS_BYTES);
    if (body === "too_large") return reply(413, { accepted: false, reason: "payload_too_large" });
    if (!body) return reply(400, { accepted: false, reason: "invalid_json" });
    // Keepalive sends from a closing page carry the token in the body.
    const token = bearer(request) || (typeof body.accessToken === "string" ? body.accessToken.trim() : "");
    if (!await store.verify(token, "access")) return reply(401, { accepted: false, reason: "unauthorized" });
    let operation;
    try { operation = normalizeProgressOperation(body); }
    catch (error) {
      const reason = (error as { reason?: string }).reason;
      if ((error as { statusCode?: number }).statusCode === 400) return reply(400, { accepted: false, reason });
      throw error;
    }
    const result = await store.progress(operation);
    if (!result) return reply(409, { accepted: false, reason: "no_snapshot" });
    return reply(200, { accepted: true, applied: result.applied, ...(result.reason ? { reason: result.reason } : {}) });
  }

  if (!await store.verify(bearer(request), "access")) return reply(401, { error: "unauthorized" });

  if (action === "account-sync-pull" && (method === "GET" || method === "POST")) {
    const stored = await store.read();
    return reply(200, {
      payload: stored?.payload ?? null,
      source: stored ? "selfhost" : null,
      updatedAt: stored?.updatedAt ?? null,
      payloadUpdatedAt: stored?.updatedAt ?? null
    });
  }
  if (action === "account-sync-cursor") {
    const stored = await store.read();
    return reply(200, { cursor: Date.now(), revision: stored?.revision ?? null });
  }
  if (action === "account-sync-push" && method === "POST") {
    const body = await readBody(request, MAX_DOCUMENT_BYTES);
    if (body === "too_large") return reply(413, { accepted: false, reason: "payload_too_large" });
    let payload = body?.payload;
    if (typeof payload === "string") {
      try { payload = JSON.parse(payload) as unknown; } catch { payload = null; }
    }
    if (!payload || typeof payload !== "object" || Array.isArray(payload)) return reply(400, { accepted: false, reason: "missing_payload" });
    await store.push(payload as Record<string, unknown>, Number(body?.baseUpdatedAtMs) || 0);
    return reply(200, { accepted: true });
  }
  return reply(404, { error: "not_found" });
}

async function route(request: NextRequest, context: { params: Promise<{ action: string }> }) {
  const { action } = await context.params;
  try {
    return await handle(request, action);
  } catch (error) {
    console.error(`account sync: ${action} failed`, error);
    return reply(500, { accepted: false, error: "account_sync_failed" });
  }
}

export { route as GET, route as POST };
