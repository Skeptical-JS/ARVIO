// Remote control receiver: this tab's connection to the server's
// /api/remote/* relay (web/docs/REMOTE-CONTROL.md). It holds the SSE stream of
// commands, acknowledges each, and posts the player's status. What a command
// does is the host's business (components/shell/RemoteReceiverHost.tsx).

import type { RemoteCommandEnvelope, RemotePlayerStatus } from "./protocol";
import { parseCommandEnvelope, runRemoteCommand, type RemoteCommandHandlers } from "./commands";
import { statusSignature } from "./status";

export const RECONNECT_MIN_MS = 1_000;
export const RECONNECT_MAX_MS = 30_000;
/** The server has no remote routes (404): look again much later. */
export const UNAVAILABLE_RETRY_MS = 5 * 60_000;
export const STATUS_MIN_INTERVAL_MS = 1_000;
export const STATUS_PLAYING_INTERVAL_MS = 5_000;

/** 1 s, 2 s, 4 s … capped at 30 s. */
export function reconnectDelay(failures: number): number {
  return Math.min(RECONNECT_MAX_MS, RECONNECT_MIN_MS * 2 ** Math.max(0, Math.min(failures, 10)));
}

/** Marker from delayAfterRefusal: refresh the token, then retry on the normal schedule. */
export const REFRESH_AND_RETRY = -1;

/**
 * How long to wait after /events refused the stream, by its HTTP status:
 * 401 a stale token (refresh), 404 no remote routes here, 400 invalid_device
 * (retrying the same ids will not help), 503 too_many_devices (the list is
 * full until devices age out). Anything else: the normal backoff.
 */
export function delayAfterRefusal(status: number | null, backoff: number): number {
  if (status === 401) return REFRESH_AND_RETRY;
  if (status === 404 || status === 400) return UNAVAILABLE_RETRY_MS;
  if (status === 503) return Math.max(backoff, 2 * RECONNECT_MAX_MS);
  return backoff;
}

export type ReceiverIdentity = { deviceId: string; tabId: string; name: string; platform: string };

type EventSourceLike = {
  addEventListener(type: string, listener: (event: MessageEvent) => void): void;
  close(): void;
  onerror: ((event: Event) => void) | null;
};

export type ReceiverOptions = {
  identity: () => ReceiverIdentity;
  /** A current access token (refreshes when it is about to expire). */
  token: () => Promise<string>;
  /** Force a new token after the server refused one. */
  refreshToken: () => Promise<void>;
  handlers: RemoteCommandHandlers;
  /** The status to report now (null = no player open). */
  status: () => RemotePlayerStatus | null;
  /** The profile in use in this tab (null = none open): "Play on" lists only tabs on the phone's profile. */
  profileId: () => string | null;
  /** Visible and focused, or playing: the server sends commands to the most recently active tab. */
  active: () => boolean;
  /** Seen once per command: e.g. a toast for playMedia. */
  onCommandSeen?: (envelope: RemoteCommandEnvelope) => void;
  base?: string;
  createEventSource?: (url: string) => EventSourceLike;
  fetch?: typeof fetch;
  now?: () => number;
};

export class RemoteReceiver {
  private source: EventSourceLike | null = null;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
  private tickTimer: ReturnType<typeof setInterval> | null = null;
  private failures = 0;
  private stopped = true;
  private connected = false;
  private generation = 0;
  private lastPostAt = 0;
  private lastSignature = "";
  private lastActive: boolean | null = null;
  private lastName = "";
  private lastProfileId: string | null = null;
  private posting = false;
  private pending = false;
  private forceDue = false;

  constructor(private readonly options: ReceiverOptions) {}

  start() {
    if (!this.stopped) return;
    this.stopped = false;
    this.failures = 0;
    void this.connect();
    this.tickTimer = setInterval(() => this.tick(false), STATUS_MIN_INTERVAL_MS);
  }

  stop() {
    this.stopped = true;
    this.generation += 1;
    this.connected = false;
    this.source?.close();
    this.source = null;
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    this.reconnectTimer = null;
    if (this.tickTimer) clearInterval(this.tickTimer);
    this.tickTimer = null;
  }

  /** Something the phone shows changed: post soon (at most once a second). */
  notify() {
    this.tick(false);
  }

  /** Post now (still at most once a second): after a command, on focus or visibility changes. */
  flush() {
    this.tick(true);
  }

  private url(path: string) {
    return `${this.options.base ?? ""}/api/remote/${path}`;
  }

  private eventsUrl(token: string) {
    const identity = this.options.identity();
    const query = new URLSearchParams({ deviceId: identity.deviceId, tabId: identity.tabId, name: identity.name, platform: identity.platform, access_token: token });
    return `${this.url("events")}?${query.toString()}`;
  }

  private now() {
    return this.options.now ? this.options.now() : Date.now();
  }

  private async connect() {
    const generation = ++this.generation;
    this.connected = false;
    let token: string;
    try {
      token = await this.options.token();
    } catch {
      this.scheduleReconnect(generation, reconnectDelay(this.failures++));
      return;
    }
    if (this.stopped || generation !== this.generation) return;
    const create = this.options.createEventSource ?? ((url: string) => new EventSource(url) as unknown as EventSourceLike);
    let source: EventSourceLike;
    try {
      source = create(this.eventsUrl(token));
    } catch {
      this.scheduleReconnect(generation, reconnectDelay(this.failures++));
      return;
    }
    this.source = source;
    let helloSeen = false;
    source.addEventListener("hello", () => {
      if (generation !== this.generation) return;
      helloSeen = true;
      this.failures = 0;
      this.connected = true;
      this.lastSignature = "";
      this.lastActive = null;
      this.tick(true);
    });
    source.addEventListener("command", (event) => {
      if (generation !== this.generation) return;
      void this.handleCommand(String(event.data ?? ""));
    });
    source.onerror = () => {
      if (generation !== this.generation) return;
      // EventSource retries on its own with the same (maybe expired) token;
      // reconnect ourselves with a fresh one and a growing delay instead.
      source.close();
      if (this.source === source) this.source = null;
      this.connected = false;
      void this.afterError(generation, helloSeen);
    };
  }

  private async afterError(generation: number, helloSeen: boolean) {
    let delay = reconnectDelay(this.failures++);
    if (!helloSeen) {
      // The stream never opened: ask why, to refresh a refused token or to stop
      // knocking every 30 s on a server that will keep refusing.
      delay = delayAfterRefusal(await this.probe(), delay);
      if (delay === REFRESH_AND_RETRY) {
        await this.options.refreshToken().catch(() => undefined);
        delay = reconnectDelay(this.failures - 1);
      }
    }
    this.scheduleReconnect(generation, delay);
  }

  /** The HTTP status /events answers now (the body of a 200 is not read). */
  private async probe(): Promise<number | null> {
    const controller = new AbortController();
    try {
      const token = await this.options.token();
      const response = await (this.options.fetch ?? fetch)(this.eventsUrl(token), { cache: "no-store", signal: controller.signal });
      return response.status;
    } catch {
      return null;
    } finally {
      controller.abort();
    }
  }

  private scheduleReconnect(generation: number, delay: number) {
    if (this.stopped || generation !== this.generation) return;
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      if (!this.stopped && generation === this.generation) void this.connect();
    }, delay);
  }

  private async handleCommand(data: string) {
    const parsed = parseCommandEnvelope(data);
    if (!parsed) return;
    if (parsed.envelope) this.options.onCommandSeen?.(parsed.envelope);
    const ack = await runRemoteCommand(parsed.envelope, this.options.handlers);
    await this.post("ack", { commandId: parsed.commandId, ack });
    // Let the player apply it, then tell the phone.
    setTimeout(() => this.flush(), 400);
  }

  private tick(requested: boolean) {
    if (this.stopped || !this.connected) return;
    const force = requested || this.forceDue;
    if (this.posting) { this.pending = true; this.forceDue = force; return; }
    const now = this.now();
    const status = this.options.status();
    const active = this.options.active();
    const name = this.options.identity().name;
    const profileId = this.options.profileId();
    const signature = statusSignature(status);
    const changed = signature !== this.lastSignature || active !== this.lastActive || name !== this.lastName || profileId !== this.lastProfileId;
    const playingDue = status?.state === "playing" && now - this.lastPostAt >= STATUS_PLAYING_INTERVAL_MS;
    if (!force && !changed && !playingDue) return;
    if (now - this.lastPostAt < STATUS_MIN_INTERVAL_MS) {
      // Too soon: the 1 s tick picks it up.
      this.forceDue = force;
      return;
    }
    this.forceDue = false;
    this.lastSignature = signature;
    this.lastActive = active;
    this.lastName = name;
    this.lastProfileId = profileId;
    this.lastPostAt = now;
    void this.postStatus(status, active, profileId);
  }

  private async postStatus(status: RemotePlayerStatus | null, active: boolean, profileId: string | null) {
    const identity = this.options.identity();
    this.posting = true;
    try {
      await this.post("status", { deviceId: identity.deviceId, tabId: identity.tabId, name: identity.name, platform: identity.platform, active, profileId, status });
    } finally {
      this.posting = false;
      if (this.pending) { this.pending = false; this.tick(false); }
    }
  }

  private async post(path: "ack" | "status", body: Record<string, unknown>, retried = false): Promise<boolean> {
    try {
      const token = await this.options.token();
      const response = await (this.options.fetch ?? fetch)(this.url(path), {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
        body: JSON.stringify(body),
        cache: "no-store",
        keepalive: path === "status" && body.status === null
      });
      if (response.status === 401 && !retried) {
        await this.options.refreshToken();
        return this.post(path, body, true);
      }
      return response.ok;
    } catch {
      return false;
    }
  }
}

