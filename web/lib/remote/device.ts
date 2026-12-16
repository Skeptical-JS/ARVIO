// Remote control (web/docs/REMOTE-CONTROL.md): who this browser tab is to the
// server and to the phones that control it.
//
//   deviceId  one per browser profile (localStorage), shared by its tabs
//   tabId     one per tab (sessionStorage); the server sends commands to the
//             tab of a device that was active most recently
//   name      what the phone lists ("Chrome on Windows" by default)
//   enabled   "Let phones control this browser" in Settings (default on)

import { REMOTE_LIMITS } from "./protocol";

export const REMOTE_DEVICE_ID_KEY = "arvio.web.remote.deviceId";
export const REMOTE_DEVICE_NAME_KEY = "arvio.web.remote.deviceName";
export const REMOTE_ENABLED_KEY = "arvio.web.remote.enabled";
export const REMOTE_TAB_ID_KEY = "arvio.web.remote.tabId";
/** Same-tab notice that the name or the enabled switch changed. */
export const REMOTE_SETTINGS_EVENT = "arvio:remote-settings";

type KeyValueStorage = Pick<Storage, "getItem" | "setItem" | "removeItem">;

function browserStorage(kind: "localStorage" | "sessionStorage"): KeyValueStorage | null {
  try {
    return typeof window !== "undefined" ? window[kind] : null;
  } catch {
    return null;
  }
}

function read(storage: KeyValueStorage | null, key: string): string | null {
  try { return storage?.getItem(key) ?? null; } catch { return null; }
}

function write(storage: KeyValueStorage | null, key: string, value: string | null) {
  try {
    if (value === null) storage?.removeItem(key);
    else storage?.setItem(key, value);
  } catch { /* private mode or full storage: keep the in-memory value */ }
}

const ID_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

/** A random id that matches REMOTE_LIMITS.deviceIdPattern ([A-Za-z0-9_-]{8,64}). */
export function newRemoteId(length = 22, random: (bytes: Uint8Array) => Uint8Array = defaultRandom): string {
  const bytes = random(new Uint8Array(length));
  let id = "";
  for (let index = 0; index < length; index += 1) id += ID_ALPHABET[bytes[index] % ID_ALPHABET.length];
  return id;
}

function defaultRandom(bytes: Uint8Array) {
  if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") return crypto.getRandomValues(bytes);
  for (let index = 0; index < bytes.length; index += 1) bytes[index] = Math.floor(Math.random() * 256);
  return bytes;
}

export function isRemoteId(value: unknown): value is string {
  return typeof value === "string" && REMOTE_LIMITS.deviceIdPattern.test(value);
}

function storedId(storage: KeyValueStorage | null, key: string, cache: { value: string | null }) {
  if (cache.value) return cache.value;
  const existing = read(storage, key);
  if (isRemoteId(existing)) { cache.value = existing; return existing; }
  const created = newRemoteId();
  write(storage, key, created);
  cache.value = created;
  return created;
}

const deviceCache = { value: null as string | null };
const tabCache = { value: null as string | null };

/** This browser's id, created on first use. */
export function remoteDeviceId(storage: KeyValueStorage | null = browserStorage("localStorage")): string {
  return storedId(storage, REMOTE_DEVICE_ID_KEY, deviceCache);
}

/**
 * This tab's id. sessionStorage survives a reload of the same tab, so the
 * server replaces the old connection instead of listing a ghost tab. A tab
 * duplicated by the browser copies sessionStorage: the in-memory cache keeps
 * each page on the id it started with, which is enough for the server.
 */
export function remoteTabId(storage: KeyValueStorage | null = browserStorage("sessionStorage")): string {
  return storedId(storage, REMOTE_TAB_ID_KEY, tabCache);
}

/** Phone-facing name: trimmed, control characters removed, at most 60 characters. */
export function cleanRemoteName(value: unknown): string {
  if (typeof value !== "string") return "";
  // eslint-disable-next-line no-control-regex
  return value.replace(/[\u0000-\u001f\u007f-\u009f]/g, "").replace(/\s+/g, " ").trim().slice(0, REMOTE_LIMITS.maxNameLength).trim();
}

/** "Chrome on Windows", from the user agent. Order matters: Edge and Opera also say Chrome. */
export function defaultRemoteName(userAgent: string | null | undefined): string {
  const ua = userAgent ?? "";
  const browser = /Edg(?:e|A|iOS)?\//.test(ua) ? "Edge"
    : /OPR\/|Opera/.test(ua) ? "Opera"
    : /SamsungBrowser\//.test(ua) ? "Samsung Internet"
    : /Firefox\/|FxiOS\//.test(ua) ? "Firefox"
    : /Chrome\/|CriOS\/|Chromium\//.test(ua) ? "Chrome"
    : /Safari\//.test(ua) ? "Safari"
    : "Browser";
  const os = /Windows/.test(ua) ? "Windows"
    : /CrOS/.test(ua) ? "ChromeOS"
    : /iPhone|iPod/.test(ua) ? "iPhone"
    : /iPad/.test(ua) ? "iPad"
    : /Android/.test(ua) ? "Android"
    : /Macintosh|Mac OS X/.test(ua) ? "Mac"
    : /Tizen/.test(ua) ? "Tizen"
    : /Web0S|webOS/.test(ua) ? "webOS"
    : /Xbox/.test(ua) ? "Xbox"
    : /Linux/.test(ua) ? "Linux"
    : "";
  return os ? `${browser} on ${os}` : browser;
}

/** Short platform tag for the device list ("windows", "mac", …). */
export function remotePlatform(userAgent: string | null | undefined): string {
  const name = defaultRemoteName(userAgent);
  const os = name.includes(" on ") ? name.split(" on ")[1] : "";
  return os ? os.toLowerCase() : "web";
}

function userAgent() {
  return typeof navigator !== "undefined" ? navigator.userAgent : "";
}

/** The saved name, or the browser default. */
export function remoteDeviceName(storage: KeyValueStorage | null = browserStorage("localStorage"), ua: string = userAgent()): string {
  return cleanRemoteName(read(storage, REMOTE_DEVICE_NAME_KEY)) || defaultRemoteName(ua);
}

/** The name as typed in Settings ("" = use the default). */
export function savedRemoteDeviceName(storage: KeyValueStorage | null = browserStorage("localStorage")): string {
  return cleanRemoteName(read(storage, REMOTE_DEVICE_NAME_KEY));
}

export function setRemoteDeviceName(name: string, storage: KeyValueStorage | null = browserStorage("localStorage")) {
  const clean = cleanRemoteName(name);
  write(storage, REMOTE_DEVICE_NAME_KEY, clean || null);
  announce();
}

export function remoteControlEnabled(storage: KeyValueStorage | null = browserStorage("localStorage")): boolean {
  return read(storage, REMOTE_ENABLED_KEY) !== "false";
}

export function setRemoteControlEnabled(enabled: boolean, storage: KeyValueStorage | null = browserStorage("localStorage")) {
  write(storage, REMOTE_ENABLED_KEY, enabled ? "true" : "false");
  announce();
}

function announce() {
  if (typeof window !== "undefined" && typeof window.dispatchEvent === "function") window.dispatchEvent(new Event(REMOTE_SETTINGS_EVENT));
}
