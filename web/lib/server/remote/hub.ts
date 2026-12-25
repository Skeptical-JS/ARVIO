// The remote control relay of a self-hosted server: which browser tabs (receivers)
// are connected, their player status, and the commands phones (controllers) send
// them. Everything is in this Node process's memory; see web/docs/REMOTE-CONTROL.md.
import { randomUUID } from "node:crypto";
import {
  REMOTE_LIMITS,
  TV_PLATFORM,
  type RemoteCommand,
  type RemoteCommandAck,
  type RemoteCommandEnvelope,
  type RemoteDeviceSummary,
  type RemotePlayerStatus
} from "@/lib/remote/protocol";
import type { StatusBody } from "./validate";

/** One open server-sent events stream. */
export interface RemoteSink {
  send(event: string, data: unknown): void;
  comment(text: string): void;
  close(): void;
}

export interface RemoteHubOptions {
  now?: () => number;
  newId?: () => string;
  ackTimeoutMs?: number;
  heartbeatMs?: number;
  offlineRetentionMs?: number;
  maxDevices?: number;
  maxConnectionsPerDevice?: number;
  maxWatchers?: number;
  setInterval?: (run: () => void, ms: number) => unknown;
  clearInterval?: (handle: unknown) => void;
  setTimeout?: (run: () => void, ms: number) => unknown;
  clearTimeout?: (handle: unknown) => void;
}

export interface ReceiverConnection {
  readonly deviceId: string;
  readonly tabId: string;
  readonly sink: RemoteSink;
  readonly connectedAt: number;
  lastActiveAt: number;
  /** Orders activity when two events share a millisecond. */
  activeSeq: number;
}

interface TabStatus { status: RemotePlayerStatus | null; profileId: string | null; seq: number }

interface Device {
  deviceId: string;
  name: string;
  platform?: string;
  connections: Map<string, ReceiverConnection>;
  /** Newest status of each tab; the device shows the one commands would go to. */
  statuses: Map<string, TabStatus>;
  lastSeenAt: number;
  /** Set while the device has no connection. */
  offlineSince: number | null;
}

interface Watcher { deviceId: string | null; sink: RemoteSink }

interface PendingAck {
  timer: unknown;
  resolve: (ack: RemoteCommandAck | null) => void;
}

export type ConnectResult =
  | { ok: true; connection: ReceiverConnection }
  | { ok: false; error: "too_many_devices" };

export type CommandResult =
  | { delivered: true; commandId: string; ack: RemoteCommandAck | null }
  | { delivered: false; error: "device_offline" };

export const DEFAULT_DEVICE_NAME = "Web browser";
const MAX_TAB_STATUSES = 16;

export class RemoteHub {
  private readonly devices = new Map<string, Device>();
  private readonly watchers = new Set<Watcher>();
  private readonly pending = new Map<string, PendingAck>();
  private readonly options: Required<RemoteHubOptions>;
  private heartbeat: unknown = null;
  private seq = 0;

  constructor(options: RemoteHubOptions = {}) {
    this.options = {
      now: () => Date.now(),
      newId: () => randomUUID(),
      ackTimeoutMs: REMOTE_LIMITS.ackTimeoutMs,
      heartbeatMs: REMOTE_LIMITS.heartbeatMs,
      offlineRetentionMs: REMOTE_LIMITS.offlineRetentionMs,
      maxDevices: REMOTE_LIMITS.maxDevices,
      maxConnectionsPerDevice: REMOTE_LIMITS.maxConnectionsPerDevice,
      maxWatchers: 100,
      setInterval: (run, ms) => {
        const handle = setInterval(run, ms) as unknown as { unref?: () => void };
        handle.unref?.();
        return handle;
      },
      clearInterval: (handle) => clearInterval(handle as ReturnType<typeof setInterval>),
      setTimeout: (run, ms) => setTimeout(run, ms),
      clearTimeout: (handle) => clearTimeout(handle as ReturnType<typeof setTimeout>),
      ...options
    };
  }

  private now() { return this.options.now(); }

  // ---- receivers ----------------------------------------------------------

  /** Make room for a new device: drop expired ones, then the longest-offline one. */
  private reserveDevice(): boolean {
    this.prune();
    if (this.devices.size < this.options.maxDevices) return true;
    let oldest: Device | null = null;
    for (const device of this.devices.values()) {
      if (device.offlineSince !== null && (!oldest || device.lastSeenAt < oldest.lastSeenAt)) oldest = device;
    }
    if (!oldest) return false;
    this.forget(oldest);
    return true;
  }

  private forget(device: Device) {
    this.devices.delete(device.deviceId);
  }

  private deviceFor(deviceId: string, name?: string, platform?: string): Device | null {
    const existing = this.devices.get(deviceId);
    if (existing) {
      if (name) existing.name = name;
      if (platform) existing.platform = platform;
      return existing;
    }
    if (!this.reserveDevice()) return null;
    const device: Device = {
      deviceId,
      name: name || DEFAULT_DEVICE_NAME,
      ...(platform ? { platform } : {}),
      connections: new Map(),
      statuses: new Map(),
      lastSeenAt: this.now(),
      offlineSince: this.now()
    };
    this.devices.set(deviceId, device);
    return device;
  }

  /**
   * Registers a tab's stream. A newer stream for the same tab replaces (closes) the
   * older one; past the per-device limit the least recently active stream is closed.
   */
  connectReceiver(identity: { deviceId: string; tabId: string; name?: string; platform?: string }, sink: RemoteSink): ConnectResult {
    const device = this.deviceFor(identity.deviceId, identity.name, identity.platform);
    if (!device) return { ok: false, error: "too_many_devices" };
    const now = this.now();
    const connection: ReceiverConnection = {
      deviceId: identity.deviceId, tabId: identity.tabId, sink, connectedAt: now, lastActiveAt: now, activeSeq: ++this.seq
    };
    const replaced = device.connections.get(identity.tabId);
    device.connections.set(identity.tabId, connection);
    const evicted: ReceiverConnection[] = replaced ? [replaced] : [];
    while (device.connections.size > this.options.maxConnectionsPerDevice) {
      const stale = [...device.connections.values()].reduce((a, b) => (b.activeSeq < a.activeSeq ? b : a));
      device.connections.delete(stale.tabId);
      evicted.push(stale);
    }
    device.offlineSince = null;
    device.lastSeenAt = now;
    for (const old of evicted) closeQuietly(old.sink);
    this.ensureHeartbeat();
    this.devicesChanged(device.deviceId);
    return { ok: true, connection };
  }

  /** A tab's stream ended. Safe to call more than once, or for a replaced stream. */
  disconnectReceiver(connection: ReceiverConnection) {
    const device = this.devices.get(connection.deviceId);
    if (!device || device.connections.get(connection.tabId) !== connection) return;
    device.connections.delete(connection.tabId);
    device.lastSeenAt = this.now();
    if (!device.connections.size) device.offlineSince = this.now();
    this.stopHeartbeatIfIdle();
    this.devicesChanged(device.deviceId);
  }

  /** The connection a command for this device goes to: the most recently active one. */
  private target(device: Device): ReceiverConnection | null {
    let best: ReceiverConnection | null = null;
    for (const connection of device.connections.values()) {
      if (!best || connection.activeSeq > best.activeSeq) best = connection;
    }
    return best;
  }

  /** What the tab commands go to last posted, or the newest post while that tab has none. */
  private effectivePost(device: Device): TabStatus | null {
    const target = this.target(device);
    const own = target ? device.statuses.get(target.tabId) : undefined;
    if (own) return own;
    let newest: TabStatus | null = null;
    for (const entry of device.statuses.values()) if (!newest || entry.seq > newest.seq) newest = entry;
    return newest;
  }

  /** POST /api/remote/status. False only when the device list is full. */
  postStatus(body: StatusBody): boolean {
    const known = this.devices.get(body.deviceId);
    const listChanged = !known || (body.name !== undefined && body.name !== known.name) ||
      (body.platform !== undefined && body.platform !== known.platform);
    const device = this.deviceFor(body.deviceId, body.name, body.platform);
    if (!device) return false;
    const before = this.effectivePost(device);
    const now = this.now();
    const connection = device.connections.get(body.tabId);
    if (connection && body.active) {
      connection.lastActiveAt = now;
      connection.activeSeq = ++this.seq;
    }
    device.statuses.delete(body.tabId);
    device.statuses.set(body.tabId, { status: body.status, profileId: body.profileId, seq: ++this.seq });
    while (device.statuses.size > MAX_TAB_STATUSES) {
      const oldest = [...device.statuses.entries()].find(([tabId]) => !device.connections.has(tabId)) ?? [...device.statuses.entries()][0];
      device.statuses.delete(oldest[0]);
    }
    device.lastSeenAt = now;
    const after = this.effectivePost(device);
    const profileChanged = (after?.profileId ?? null) !== (before?.profileId ?? null);
    if (listChanged || profileChanged) this.devicesChanged(device.deviceId);
    if (after?.status !== before?.status || this.target(device)?.tabId === body.tabId) {
      this.broadcast(device.deviceId, "status", { deviceId: device.deviceId, status: after?.status ?? null });
    }
    return true;
  }

  // ---- controllers --------------------------------------------------------

  /** Online devices, then ones offline for less than the retention time; newest activity first. */
  listDevices(): RemoteDeviceSummary[] {
    this.prune();
    return [...this.devices.values()]
      .sort((a, b) => this.activity(b) - this.activity(a))
      .map((device) => this.summary(device));
  }

  /** When the device last did something: connected, posted a status, or went away. */
  private activity(device: Device) {
    let latest = device.lastSeenAt;
    for (const connection of device.connections.values()) latest = Math.max(latest, connection.lastActiveAt);
    return latest;
  }

  private summary(device: Device): RemoteDeviceSummary {
    const online = device.connections.size > 0;
    const post = this.effectivePost(device);
    return {
      deviceId: device.deviceId,
      name: device.name,
      kind: device.platform === TV_PLATFORM ? "tv" : "web",
      ...(device.platform ? { platform: device.platform } : {}),
      online,
      // An online device is being seen right now.
      lastSeenAt: online ? this.now() : device.lastSeenAt,
      profileId: post?.profileId ?? null,
      status: post?.status ?? null
    };
  }

  /** Sends a command to the device's active tab and waits for its ack (null after the timeout). */
  async sendCommand(deviceId: string, command: RemoteCommand, from?: { deviceId?: string; name?: string }): Promise<CommandResult> {
    const device = this.devices.get(deviceId);
    if (!device || !this.target(device)) return { delivered: false, error: "device_offline" };
    const commandId = this.options.newId();
    const envelope: RemoteCommandEnvelope = { commandId, command, ...(from ? { from } : {}), sentAt: this.now() };
    const ack = new Promise<RemoteCommandAck | null>((resolve) => {
      const timer = this.options.setTimeout(() => {
        this.pending.delete(commandId);
        resolve(null);
      }, this.options.ackTimeoutMs);
      this.pending.set(commandId, { timer, resolve });
    });
    // A stream that fails to take the write is dead: drop it and try the next tab.
    let delivered = false;
    for (let target = this.target(device); target && !delivered; target = this.target(device)) {
      try {
        target.sink.send("command", envelope);
        delivered = true;
      } catch {
        this.disconnectReceiver(target);
      }
    }
    if (!delivered) {
      this.settle(commandId, null);
      return { delivered: false, error: "device_offline" };
    }
    return { delivered: true, commandId, ack: await ack };
  }

  private settle(commandId: string, value: RemoteCommandAck | null): boolean {
    const pending = this.pending.get(commandId);
    if (!pending) return false;
    this.pending.delete(commandId);
    this.options.clearTimeout(pending.timer);
    pending.resolve(value);
    return true;
  }

  /** POST /api/remote/ack: false for an unknown or expired command. */
  ack(commandId: string, ack: RemoteCommandAck): boolean {
    return this.settle(commandId, ack);
  }

  /** A controller's live view of all devices, or of one. Returns the unsubscribe function. */
  watch(deviceId: string | null, sink: RemoteSink): () => void {
    const watcher: Watcher = { deviceId, sink };
    this.watchers.add(watcher);
    if (this.watchers.size > this.options.maxWatchers) {
      const oldest = this.watchers.values().next().value as Watcher;
      this.watchers.delete(oldest);
      closeQuietly(oldest.sink);
    }
    this.ensureHeartbeat();
    this.deliver(watcher, "devices", { devices: this.devicesFor(watcher) });
    return () => {
      if (this.watchers.delete(watcher)) this.stopHeartbeatIfIdle();
    };
  }

  private devicesFor(watcher: Watcher) {
    const all = this.listDevices();
    return watcher.deviceId ? all.filter((device) => device.deviceId === watcher.deviceId) : all;
  }

  private deliver(watcher: Watcher, event: string, data: unknown) {
    try { watcher.sink.send(event, data); }
    catch {
      this.watchers.delete(watcher);
      closeQuietly(watcher.sink);
    }
  }

  private broadcast(deviceId: string, event: string, data: unknown) {
    for (const watcher of [...this.watchers]) {
      if (!watcher.deviceId || watcher.deviceId === deviceId) this.deliver(watcher, event, data);
    }
  }

  private devicesChanged(deviceId: string | null) {
    if (!this.watchers.size) return;
    let all: RemoteDeviceSummary[] | null = null;
    for (const watcher of [...this.watchers]) {
      if (deviceId && watcher.deviceId && watcher.deviceId !== deviceId) continue;
      all ??= this.listDevices();
      const devices = watcher.deviceId ? all.filter((device) => device.deviceId === watcher.deviceId) : all;
      this.deliver(watcher, "devices", { devices });
    }
  }

  // ---- housekeeping -------------------------------------------------------

  /** Forget devices that have been offline longer than the retention time. Returns their ids. */
  prune(): string[] {
    const cutoff = this.now() - this.options.offlineRetentionMs;
    const removed: string[] = [];
    for (const device of [...this.devices.values()]) {
      if (device.offlineSince !== null && device.offlineSince <= cutoff) {
        this.forget(device);
        removed.push(device.deviceId);
      }
    }
    return removed;
  }

  /** Every heartbeat: a ping on every stream, and expired devices leave watchers' lists. */
  tick() {
    for (const device of this.devices.values()) {
      for (const connection of [...device.connections.values()]) {
        try { connection.sink.comment("ping"); }
        catch { this.disconnectReceiver(connection); }
      }
    }
    for (const watcher of [...this.watchers]) {
      try { watcher.sink.comment("ping"); }
      catch {
        this.watchers.delete(watcher);
        closeQuietly(watcher.sink);
      }
    }
    for (const deviceId of this.prune()) this.devicesChanged(deviceId);
    this.stopHeartbeatIfIdle();
  }

  private streamCount() {
    let count = this.watchers.size;
    for (const device of this.devices.values()) count += device.connections.size;
    return count;
  }

  private ensureHeartbeat() {
    if (this.heartbeat === null) this.heartbeat = this.options.setInterval(() => this.tick(), this.options.heartbeatMs);
  }

  private stopHeartbeatIfIdle() {
    if (this.heartbeat !== null && !this.streamCount()) {
      this.options.clearInterval(this.heartbeat);
      this.heartbeat = null;
    }
  }
}

function closeQuietly(sink: RemoteSink) {
  try { sink.close(); } catch { /* already closed */ }
}

const GLOBAL_KEY = "__arvioRemoteHub";

/** The process-wide hub. Kept on globalThis so Next's dev reloads reuse it. */
export function remoteHub(): RemoteHub {
  const scope = globalThis as typeof globalThis & { [GLOBAL_KEY]?: RemoteHub };
  return (scope[GLOBAL_KEY] ??= new RemoteHub());
}
