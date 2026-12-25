// Password login for a self-hosted server (ARVIO_PASSWORD_HASH). With it set, middleware.ts
// lets nobody past the login page, and /api/account/auth-login hands out sessions only for the
// password or the cookie the login page sets.
import { createHash, createHmac, scrypt, timingSafeEqual } from "node:crypto";

type Env = Record<string, string | undefined>;

export const SITE_COOKIE = "arvio_site";
export const SITE_COOKIE_TTL_S = 180 * 24 * 60 * 60;
const HASH_FORMAT = /^scrypt:(\d{1,7}):(\d{1,2}):(\d{1,2}):([A-Za-z0-9_-]{16,}):([A-Za-z0-9_-]{43,})$/;
const MAX_PASSWORD_LENGTH = 1024;

/**
 * The configured hash, or "" when no password is set. A malformed value still counts as set:
 * the server then refuses everyone instead of silently opening up.
 */
export function passwordHash(env: Env = process.env) {
  return env.NEXT_PUBLIC_SELF_HOSTED === "true" ? (env.ARVIO_PASSWORD_HASH ?? "").trim() : "";
}

/** Changes with the password (the hash is salted), so sessions made with an old one stop working. */
export function passwordFingerprint(hash: string) {
  return hash ? createHash("sha256").update(`arvio-session:${hash}`).digest("hex").slice(0, 32) : "";
}

export async function verifyPassword(password: unknown, hash: string): Promise<boolean> {
  const match = HASH_FORMAT.exec(hash);
  if (!match || typeof password !== "string" || !password || password.length > MAX_PASSWORD_LENGTH) return false;
  const [, n, r, p, salt, encoded] = match;
  const expected = Buffer.from(encoded, "base64url");
  try {
    const actual = await new Promise<Buffer>((done, reject) => {
      scrypt(password.normalize("NFKC"), salt, expected.length,
        { N: Number(n), r: Number(r), p: Number(p), maxmem: 128 * 1024 * 1024 },
        (error, key) => (error ? reject(error) : done(key)));
    });
    return timingSafeEqual(actual, expected);
  } catch (error) {
    console.error("ARVIO_PASSWORD_HASH cannot be used", error);
    return false;
  }
}

function sign(value: string, hash: string) {
  return createHmac("sha256", createHash("sha256").update(`arvio-site-cookie:${hash}`).digest()).update(value).digest();
}

export function issueSiteCookie(hash: string, now = Date.now()) {
  const expires = String(Math.floor(now / 1000) + SITE_COOKIE_TTL_S);
  return `${expires}.${sign(expires, hash).toString("base64url")}`;
}

export function verifySiteCookie(cookie: string | undefined, hash: string, now = Date.now()) {
  const match = /^(\d{10,12})\.([A-Za-z0-9_-]{43})$/.exec(cookie ?? "");
  if (!hash || !match || Number(match[1]) * 1000 <= now) return false;
  const actual = Buffer.from(match[2], "base64url");
  const expected = sign(match[1], hash);
  return actual.length === expected.length && timingSafeEqual(actual, expected);
}

/** This server's login cookie from a Cookie header. */
export function readSiteCookie(headers: Headers) {
  for (const part of (headers.get("cookie") ?? "").split(";")) {
    const [name, ...value] = part.trim().split("=");
    if (name === SITE_COOKIE) return value.join("=");
  }
  return undefined;
}

/** Set-Cookie value; an empty [value] clears the cookie. */
export function siteCookieHeader(value: string, secure: boolean) {
  return `${SITE_COOKIE}=${value}; Path=/; HttpOnly; SameSite=Lax; Max-Age=${value ? SITE_COOKIE_TTL_S : 0}${secure ? "; Secure" : ""}`;
}

export function isHttps(request: Request) {
  const forwarded = request.headers.get("x-forwarded-proto")?.split(",")[0].trim();
  return (forwarded || new URL(request.url).protocol.replace(":", "")) === "https";
}

/** Tailscale marks requests from the public internet; it strips the header from everyone else's. */
export function isFunnelRequest(headers: Headers) {
  return Boolean(headers.get("tailscale-funnel-request"));
}

/** The body as text, or null past [limit] bytes, without buffering the rest: anyone can call the login. */
export async function readLimitedText(request: Request, limit: number): Promise<string | null> {
  if (Number(request.headers.get("content-length") ?? 0) > limit) return null;
  if (!request.body) return "";
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let size = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > limit) {
      await reader.cancel().catch(() => undefined);
      return null;
    }
    chunks.push(value);
  }
  return Buffer.concat(chunks).toString("utf8");
}

// Wrong passwords: per address, plus a ceiling for the whole server in case addresses are
// spoofed or spread out. Counted before the check, so parallel guesses cannot slip through.
const WINDOW_MS = 15 * 60 * 1000;
const MAX_PER_ADDRESS = 10;
const MAX_TOTAL = 100;
const MAX_TRACKED = 1000;
interface Attempts { count: number; resetAt: number }

export class LoginLimiter {
  private readonly attempts = new Map<string, Attempts>();

  private entry(key: string, now: number) {
    const current = this.attempts.get(key);
    if (current && current.resetAt > now) return current;
    const created = { count: 0, resetAt: now + WINDOW_MS };
    this.attempts.set(key, created);
    return created;
  }

  /** Seconds to wait, or 0 when this attempt may go ahead. */
  begin(address: string, now = Date.now()) {
    if (this.attempts.size > MAX_TRACKED) {
      for (const [key, value] of this.attempts) if (value.resetAt <= now) this.attempts.delete(key);
    }
    const total = this.entry("total", now);
    if (total.count >= MAX_TOTAL) return Math.ceil((total.resetAt - now) / 1000);
    const own = this.entry(`ip:${address}`, now);
    if (own.count >= MAX_PER_ADDRESS) return Math.ceil((own.resetAt - now) / 1000);
    total.count += 1;
    own.count += 1;
    return 0;
  }

  succeed(address: string) {
    this.attempts.delete(`ip:${address}`);
    const total = this.attempts.get("total");
    if (total && total.count > 0) total.count -= 1;
  }
}

// Next bundles each route separately; the limiter must be one object for all of them.
const shared = globalThis as typeof globalThis & { __arvioLoginLimiter?: LoginLimiter };

function clientAddress(headers: Headers) {
  // The last hop is the one our own proxy added; earlier ones can be made up by the client.
  return headers.get("x-forwarded-for")?.split(",").pop()?.trim().slice(0, 64) || "unknown";
}

export type PasswordCheck = { ok: true } | { ok: false; retryAfter: number };

export async function checkPassword(headers: Headers, password: unknown, hash: string): Promise<PasswordCheck> {
  const limiter = shared.__arvioLoginLimiter ??= new LoginLimiter();
  const address = clientAddress(headers);
  const retryAfter = limiter.begin(address);
  if (retryAfter) return { ok: false, retryAfter };
  if (!await verifyPassword(password, hash)) return { ok: false, retryAfter: 0 };
  limiter.succeed(address);
  return { ok: true };
}
