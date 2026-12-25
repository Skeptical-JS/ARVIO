// The household account of a self-hosted ARVIO server with trusted-network sync
// (ARVIO_TRUSTED_NETWORK_SYNC=true). One account document, stored on disk, that
// every browser opening this server reads and writes, like an ARVIO Cloud account.
import { createHash, createHmac, randomBytes, randomUUID, timingSafeEqual } from "node:crypto";
import { mkdir, open, readFile, readdir, rename, unlink } from "node:fs/promises";
import { resolve } from "node:path";
import { passwordFingerprint, passwordHash } from "../siteAuth";
import { mergeIntoStored, type Payload } from "./merge";
import { applyProgressOperation, type ProgressOperation } from "./vendor/syncMerge";

export const HOUSEHOLD_EMAIL = "household@arvio.local";
const ISSUER = "arvio-selfhost";
const ACCESS_TTL_S = 7 * 24 * 60 * 60;
const REFRESH_TTL_S = 400 * 24 * 60 * 60;
const BACKUPS_KEPT = 7;

export function trustedSyncEnabled(env: Record<string, string | undefined> = process.env) {
  return env.NEXT_PUBLIC_SELF_HOSTED === "true" && env.ARVIO_TRUSTED_NETWORK_SYNC === "true";
}

export function accountDirectory(env: Record<string, string | undefined> = process.env) {
  return resolve(env.ACCOUNT_SYNC_DIR || ".data/account-sync");
}

interface Identity { userId: string; secret: string }
interface Stored { payload: Payload; updatedAt: number; revision: string }

const base64url = (value: string | Buffer) => Buffer.from(value).toString("base64url");

async function writeAtomic(path: string, data: string) {
  const temporary = `${path}.${randomBytes(8).toString("hex")}.tmp`;
  try {
    const file = await open(temporary, "wx", 0o600);
    try { await file.writeFile(data); await file.sync(); }
    finally { await file.close(); }
    await rename(temporary, path);
  } finally {
    await unlink(temporary).catch(() => undefined);
  }
}

async function readJson<T>(path: string): Promise<T | null> {
  try { return JSON.parse(await readFile(path, "utf8")) as T; }
  catch (error) {
    if ((error as NodeJS.ErrnoException).code === "ENOENT") return null;
    throw error;
  }
}

export class AccountStore {
  private queue: Promise<unknown> = Promise.resolve();
  private identity: Promise<Identity> | null = null;

  /** [fingerprint] ties sessions to the server's password; "" when it has none. */
  constructor(private readonly directory: string, private readonly fingerprint = "") {}

  private path(name: string) { return resolve(this.directory, name); }

  /** One writer at a time: the server is a single Node process. */
  private serial<T>(run: () => Promise<T>): Promise<T> {
    const task = this.queue.catch(() => undefined).then(run);
    this.queue = task.catch(() => undefined);
    return task;
  }

  private loadIdentity(): Promise<Identity> {
    this.identity ??= this.serial(async () => {
      await mkdir(this.directory, { recursive: true, mode: 0o700 });
      const existing = await readJson<Identity>(this.path("identity.json"));
      if (existing?.userId && /^[a-f0-9]{64}$/.test(existing.secret ?? "")) return existing;
      const created = { userId: randomUUID(), secret: randomBytes(32).toString("hex") };
      await writeAtomic(this.path("identity.json"), JSON.stringify(created));
      return created;
    }).catch((error) => { this.identity = null; throw error; });
    return this.identity;
  }

  private sign(identity: Identity, claims: Record<string, unknown>) {
    const body = `${base64url(JSON.stringify({ alg: "HS256", typ: "JWT" }))}.${base64url(JSON.stringify(claims))}`;
    return `${body}.${createHmac("sha256", Buffer.from(identity.secret, "hex")).update(body).digest("base64url")}`;
  }

  /** The household user id, or null for a missing, forged or expired token. */
  async verify(token: string, type: "access" | "refresh"): Promise<string | null> {
    const parts = token.split(".");
    if (parts.length !== 3 || token.length > 4096) return null;
    const identity = await this.loadIdentity();
    const expected = createHmac("sha256", Buffer.from(identity.secret, "hex")).update(`${parts[0]}.${parts[1]}`).digest();
    const actual = Buffer.from(parts[2], "base64url");
    if (actual.length !== expected.length || !timingSafeEqual(actual, expected)) return null;
    try {
      const claims = JSON.parse(Buffer.from(parts[1], "base64url").toString("utf8")) as Record<string, unknown>;
      if (claims.iss !== ISSUER || claims.typ !== type || claims.sub !== identity.userId) return null;
      // Made before the password was set, or with an old one.
      if (this.fingerprint && claims.pwd !== this.fingerprint) return null;
      if (typeof claims.exp !== "number" || claims.exp * 1000 <= Date.now()) return null;
      return identity.userId;
    } catch {
      return null;
    }
  }

  /** A session in the shape ARVIO Cloud's auth-login returns. */
  async issueSession() {
    const identity = await this.loadIdentity();
    const now = Math.floor(Date.now() / 1000);
    const claims = { iss: ISSUER, sub: identity.userId, email: HOUSEHOLD_EMAIL, iat: now, ...(this.fingerprint ? { pwd: this.fingerprint } : {}) };
    return {
      access_token: this.sign(identity, { ...claims, typ: "access", exp: now + ACCESS_TTL_S }),
      refresh_token: this.sign(identity, { ...claims, typ: "refresh", exp: now + REFRESH_TTL_S, jti: randomBytes(8).toString("hex") }),
      expires_in: ACCESS_TTL_S,
      token_type: "bearer",
      user: { id: identity.userId, email: HOUSEHOLD_EMAIL }
    };
  }

  read(): Promise<Stored | null> {
    return readJson<Stored>(this.path("account.json"));
  }

  private async save(payload: Payload, previous: Stored | null) {
    const updatedAt = Date.now();
    const data = JSON.stringify({ payload, updatedAt, revision: "" });
    const revision = createHash("sha256").update(data).digest("hex").slice(0, 24);
    await writeAtomic(this.path("account.json"), JSON.stringify({ payload, updatedAt, revision }));
    if (previous) await this.backup(previous).catch((error) => console.error("account sync: backup failed", error));
  }

  /** Keep the last document of each day for a week, so a bad upload can be undone by hand. */
  private async backup(previous: Stored) {
    const directory = this.path("backups");
    await mkdir(directory, { recursive: true, mode: 0o700 });
    const day = new Date(previous.updatedAt || Date.now()).toISOString().slice(0, 10);
    await writeAtomic(resolve(directory, `account-${day}.json`), JSON.stringify(previous));
    const files = (await readdir(directory)).filter((name) => /^account-\d{4}-\d{2}-\d{2}\.json$/.test(name)).sort();
    for (const name of files.slice(0, Math.max(0, files.length - BACKUPS_KEPT))) await unlink(resolve(directory, name)).catch(() => undefined);
  }

  push(incoming: Payload, baseUpdatedAtMs: number) {
    return this.serial(async () => {
      const previous = await this.read();
      await this.save(mergeIntoStored(previous?.payload ?? null, incoming, baseUpdatedAtMs), previous);
    });
  }

  /** One Continue Watching change; null when there is no document to merge into yet. */
  progress(operation: ProgressOperation) {
    return this.serial(async () => {
      const previous = await this.read();
      if (!previous?.payload) return null;
      const result = applyProgressOperation(previous.payload, operation);
      if (result.applied) await this.save(result.payload, null);
      return result;
    });
  }
}

let shared: { directory: string; fingerprint: string; store: AccountStore } | null = null;

export function accountStore(env: Record<string, string | undefined> = process.env) {
  const directory = accountDirectory(env);
  const fingerprint = passwordFingerprint(passwordHash(env));
  if (shared?.directory !== directory || shared.fingerprint !== fingerprint) {
    shared = { directory, fingerprint, store: new AccountStore(directory, fingerprint) };
  }
  return shared.store;
}
