// Validation for the remote control relay (/api/remote/*). Everything a phone or a
// browser tab sends is rebuilt from known fields only, so what the server relays to
// the other side is always the shape web/lib/remote/protocol.ts describes.
import {
  REMOTE_COMMAND_TYPES,
  REMOTE_LIMITS,
  type RemoteAckError,
  type RemoteCommand,
  type RemoteCommandAck,
  type RemoteMedia,
  type RemotePlayerState,
  type RemotePlayerStatus,
  type RemoteStream,
  type RemoteSubtitle,
  type RemoteTrack
} from "@/lib/remote/protocol";

type Json = Record<string, unknown>;

/** Thrown inside the parsers; callers get null instead. */
class Invalid extends Error {}

/** Longest position or duration accepted, in seconds (a week). */
export const MAX_MEDIA_SECONDS = 7 * 24 * 60 * 60;
const MAX_SEEK_DELTA_SECONDS = 3600;
const MAX_ID_LENGTH = 200;
const MAX_TITLE_LENGTH = 300;
const MAX_URL_LENGTH = 8192;
const MAX_TRACKS = 100;
const MAX_SUBTITLES = 100;
const MAX_HEADERS = 50;
const MAX_PLATFORM_LENGTH = 40;
const MAX_MESSAGE_LENGTH = 500;

const PLAYER_STATES: readonly RemotePlayerState[] = ["idle", "loading", "playing", "paused", "buffering", "ended", "error"];
const ACK_ERRORS: readonly RemoteAckError[] = [
  "no_profile", "profile_locked", "different_profile", "kids_blocked", "not_playing", "unsupported", "disabled", "cannot_open", "invalid_command", "failed"
];

// C0/C1 controls and the bidirectional overrides that can disguise a name.
const CONTROL = /[\u0000-\u001F\u007F-\u009F‪-‮⁦-⁩]/g;

const isObject = (value: unknown): value is Json => Boolean(value) && typeof value === "object" && !Array.isArray(value);

function fail(): never { throw new Invalid(); }

function object(value: unknown): Json { return isObject(value) ? value : fail(); }

/** A finite number in [min, max]; `integer` also requires a whole number. */
function number(value: unknown, min: number, max: number, integer = false): number {
  if (typeof value !== "number" || !Number.isFinite(value) || value < min || value > max) fail();
  if (integer && !Number.isInteger(value)) fail();
  return value;
}

/** A string of 1..max characters (0..max when `allowEmpty`). */
function string(value: unknown, max: number, allowEmpty = false): string {
  if (typeof value !== "string" || value.length > max || (!allowEmpty && !value.length)) fail();
  return value;
}

function boolean(value: unknown): boolean { return typeof value === "boolean" ? value : fail(); }

/** Copies `key` through `parse` only when it is present; undefined stays absent. */
function optional<T>(target: Json, source: Json, key: string, parse: (value: unknown) => T) {
  if (source[key] !== undefined) target[key] = parse(source[key]);
}

function attempt<T>(run: () => T): T | null {
  try { return run(); }
  catch (error) {
    if (error instanceof Invalid) return null;
    throw error;
  }
}

export function validId(value: unknown): value is string {
  return typeof value === "string" && REMOTE_LIMITS.deviceIdPattern.test(value);
}

/** Trimmed, control characters removed, whitespace runs collapsed, at most `max` characters. Empty when unusable. */
export function sanitizeName(value: unknown, max: number = REMOTE_LIMITS.maxNameLength): string {
  if (typeof value !== "string") return "";
  const clean = value.slice(0, max * 8).replace(CONTROL, "").replace(/\s+/g, " ").trim();
  return Array.from(clean).slice(0, max).join("").trim();
}

export const sanitizePlatform = (value: unknown) => sanitizeName(value, MAX_PLATFORM_LENGTH);

function httpUrl(value: unknown): string {
  const text = string(value, MAX_URL_LENGTH);
  if (!/^https?:\/\//i.test(text)) fail();
  return text;
}

function media(value: unknown): RemoteMedia {
  const source = object(value);
  const mediaType = source.mediaType === "movie" || source.mediaType === "tv" ? source.mediaType : fail();
  const result: Json = { tmdbId: number(source.tmdbId, 1, 2_000_000_000, true), mediaType };
  optional(result, source, "imdbId", (v) => {
    const text = string(v, 32);
    return /^tt\d{1,12}$/.test(text) ? text : fail();
  });
  optional(result, source, "title", (v) => string(v, MAX_TITLE_LENGTH, true));
  optional(result, source, "season", (v) => number(v, 0, 10_000, true));
  optional(result, source, "episode", (v) => number(v, 0, 100_000, true));
  optional(result, source, "episodeTitle", (v) => string(v, MAX_TITLE_LENGTH, true));
  optional(result, source, "posterUrl", httpUrl);
  optional(result, source, "backdropUrl", httpUrl);
  // An episode needs both numbers; a film has neither.
  if ((result.season === undefined) !== (result.episode === undefined)) fail();
  if (mediaType === "movie" && result.season !== undefined) fail();
  return result as RemoteMedia;
}

function subtitle(value: unknown): RemoteSubtitle {
  const source = object(value);
  const result: Json = { url: string(source.url, MAX_URL_LENGTH), lang: string(source.lang, 64, true) };
  optional(result, source, "label", (v) => string(v, MAX_TITLE_LENGTH, true));
  return result as RemoteSubtitle;
}

function requestHeaders(value: unknown): Record<string, string> {
  const source = object(value);
  const entries = Object.entries(source);
  if (entries.length > MAX_HEADERS) fail();
  const result: Record<string, string> = {};
  for (const [name, header] of entries) {
    if (!/^[!#$%&'*+.^_`|~0-9A-Za-z-]{1,200}$/.test(name)) fail();
    result[name] = string(header, MAX_URL_LENGTH, true);
  }
  return result;
}

function stream(value: unknown): RemoteStream {
  const source = object(value);
  const result: Json = { url: string(source.url, MAX_URL_LENGTH) };
  optional(result, source, "source", (v) => string(v, 4000, true));
  optional(result, source, "addonId", (v) => string(v, 500, true));
  optional(result, source, "addonName", (v) => string(v, MAX_TITLE_LENGTH, true));
  optional(result, source, "quality", (v) => string(v, MAX_TITLE_LENGTH, true));
  optional(result, source, "size", (v) => string(v, 100, true));
  optional(result, source, "infoHash", (v) => string(v, 128, true));
  optional(result, source, "fileIdx", (v) => number(v, 0, 1_000_000, true));
  optional(result, source, "behaviorHints", (v) => {
    const hints = object(v);
    const parsed: Json = {};
    optional(parsed, hints, "notWebReady", boolean);
    optional(parsed, hints, "filename", (x) => string(x, 1000, true));
    optional(parsed, hints, "bingeGroup", (x) => string(x, 1000, true));
    optional(parsed, hints, "proxyHeaders", (x) => {
      const proxy = object(x);
      const headers: Json = {};
      optional(headers, proxy, "request", requestHeaders);
      return headers;
    });
    return parsed;
  });
  optional(result, source, "subtitles", (v) => {
    if (!Array.isArray(v) || v.length > MAX_SUBTITLES) fail();
    return v.map(subtitle);
  });
  return result as RemoteStream;
}

function command(value: unknown): RemoteCommand {
  const source = object(value);
  const type = source.type;
  if (typeof type !== "string" || !(REMOTE_COMMAND_TYPES as readonly string[]).includes(type)) fail();
  switch (type) {
    case "seek": return { type, positionSeconds: number(source.positionSeconds, 0, MAX_MEDIA_SECONDS) };
    case "seekBy": return { type, deltaSeconds: number(source.deltaSeconds, -MAX_SEEK_DELTA_SECONDS, MAX_SEEK_DELTA_SECONDS) };
    case "volume": return { type, level: number(source.level, 0, 1) };
    case "mute": return { type, muted: boolean(source.muted) };
    case "subtitle": return { type, trackId: source.trackId === null ? null : string(source.trackId, MAX_ID_LENGTH) };
    case "audio": return { type, trackId: string(source.trackId, MAX_ID_LENGTH) };
    case "playMedia": {
      const result: Json = { type, media: media(source.media) };
      optional(result, source, "stream", stream);
      optional(result, source, "startPositionSeconds", (v) => number(v, 0, MAX_MEDIA_SECONDS));
      optional(result, source, "profileId", (v) => string(v, MAX_ID_LENGTH));
      return result as RemoteCommand;
    }
    default: return { type } as RemoteCommand;
  }
}

/** A command rebuilt from its known fields, or null when it does not match the protocol. */
export const parseCommand = (value: unknown): RemoteCommand | null => attempt(() => command(value));

/** Who sent a command. Unusable parts are dropped rather than refused. */
export function parseFrom(value: unknown): { deviceId?: string; name?: string } | undefined {
  if (!isObject(value)) return undefined;
  const result: { deviceId?: string; name?: string } = {};
  if (validId(value.deviceId)) result.deviceId = value.deviceId;
  const name = sanitizeName(value.name);
  if (name) result.name = name;
  return result.deviceId || result.name ? result : undefined;
}

function track(value: unknown): RemoteTrack {
  const source = object(value);
  const result: Json = { id: string(source.id, MAX_ID_LENGTH), label: string(source.label, MAX_TITLE_LENGTH, true) };
  optional(result, source, "lang", (v) => string(v, 64, true));
  return result as RemoteTrack;
}

function tracks(value: unknown): RemoteTrack[] {
  if (!Array.isArray(value) || value.length > MAX_TRACKS) fail();
  return value.map(track);
}

const nullableId = (value: unknown) => value === null ? null : string(value, MAX_ID_LENGTH);

function status(value: unknown): RemotePlayerStatus {
  const source = object(value);
  const state = typeof source.state === "string" && (PLAYER_STATES as readonly string[]).includes(source.state) ? source.state : fail();
  const result: Json = { state, updatedAt: number(source.updatedAt, 0, Number.MAX_SAFE_INTEGER) };
  optional(result, source, "media", media);
  optional(result, source, "positionSeconds", (v) => number(v, 0, MAX_MEDIA_SECONDS));
  optional(result, source, "durationSeconds", (v) => number(v, 0, MAX_MEDIA_SECONDS));
  optional(result, source, "volume", (v) => number(v, 0, 1));
  optional(result, source, "muted", boolean);
  optional(result, source, "subtitleTracks", tracks);
  optional(result, source, "activeSubtitleId", nullableId);
  optional(result, source, "audioTracks", tracks);
  optional(result, source, "activeAudioId", nullableId);
  optional(result, source, "canNext", boolean);
  optional(result, source, "playBlocked", boolean);
  optional(result, source, "streamLabel", (v) => string(v, MAX_TITLE_LENGTH, true));
  optional(result, source, "profileName", (v) => sanitizeName(string(v, MAX_TITLE_LENGTH, true)));
  optional(result, source, "error", (v) => string(v, MAX_MESSAGE_LENGTH, true));
  return result as RemotePlayerStatus;
}

export type StatusBody = {
  deviceId: string;
  tabId: string;
  name?: string;
  platform?: string;
  active: boolean;
  /** The profile in use in the tab; null when none is (or an older tab did not say). */
  profileId: string | null;
  status: RemotePlayerStatus | null;
};

/** POST /api/remote/status: null when invalid. `status: null` means the player is closed. */
export const parseStatusBody = (value: unknown): StatusBody | null => attempt(() => {
  const source = object(value);
  if (!validId(source.deviceId) || !validId(source.tabId)) fail();
  if (!("status" in source)) fail();
  const result: StatusBody = {
    deviceId: source.deviceId,
    tabId: source.tabId,
    active: source.active === undefined ? false : boolean(source.active),
    profileId: source.profileId === undefined || source.profileId === null ? null : string(source.profileId, MAX_ID_LENGTH),
    status: source.status === null ? null : status(source.status)
  };
  const name = sanitizeName(source.name);
  if (name) result.name = name;
  const platform = sanitizePlatform(source.platform);
  if (platform) result.platform = platform;
  return result;
});

function ack(value: unknown): RemoteCommandAck {
  const source = object(value);
  const result: Json = { ok: boolean(source.ok) };
  optional(result, source, "mode", (v) => v === "exact" || v === "auto" ? v : fail());
  optional(result, source, "error", (v) => typeof v === "string" && (ACK_ERRORS as readonly string[]).includes(v) ? v : fail());
  optional(result, source, "message", (v) => sanitizeName(string(v, MAX_MESSAGE_LENGTH * 4, true), MAX_MESSAGE_LENGTH));
  return result as RemoteCommandAck;
}

/** POST /api/remote/ack: null when invalid. */
export const parseAckBody = (value: unknown): { commandId: string; ack: RemoteCommandAck } | null => attempt(() => {
  const source = object(value);
  return { commandId: string(source.commandId, 128), ack: ack(source.ack) };
});

/** POST /api/remote/command: null when invalid. */
export const parseCommandBody = (value: unknown) => attempt(() => {
  const source = object(value);
  if (!validId(source.deviceId)) fail();
  return { deviceId: source.deviceId, command: command(source.command), from: parseFrom(source.from) };
});
