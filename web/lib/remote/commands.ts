// Remote control: checking what a phone sent and deciding what this tab does
// with it. Pure — the receiver (lib/remote/receiver.ts) and the React host
// (components/shell/RemoteReceiverHost.tsx) supply the effects.
// Contract: web/docs/REMOTE-CONTROL.md.

import type { MediaItem, Profile, StreamSource, SubtitleTrack } from "../types";
import type { PlayerTransportAction, PlayerTransportResult } from "../playerCommands";
import type { RemoteAckError, RemoteCommand, RemoteCommandAck, RemoteCommandEnvelope, RemoteMedia, RemoteStream } from "./protocol";

const MAX_TEXT = 500;
const MAX_URL = 8192;
const MAX_TRACK_ID = 200;
const MAX_SUBTITLES = 100;

const isObject = (value: unknown): value is Record<string, unknown> => typeof value === "object" && value !== null && !Array.isArray(value);
const finite = (value: unknown): value is number => typeof value === "number" && Number.isFinite(value);
const wholeNumber = (value: unknown, min: number): value is number => finite(value) && Number.isInteger(value) && value >= min;
const text = (value: unknown, max = MAX_TEXT) => typeof value === "string" && value.trim() && value.length <= max ? value.trim() : undefined;

function httpUrl(value: unknown): string | undefined {
  if (typeof value !== "string" || !value || value.length > MAX_URL) return undefined;
  try {
    const url = new URL(value);
    return url.protocol === "http:" || url.protocol === "https:" ? value : undefined;
  } catch {
    return undefined;
  }
}

function validMedia(value: unknown): RemoteMedia | null {
  if (!isObject(value)) return null;
  if (!wholeNumber(value.tmdbId, 1)) return null;
  if (value.mediaType !== "movie" && value.mediaType !== "tv") return null;
  const media: RemoteMedia = { tmdbId: value.tmdbId, mediaType: value.mediaType };
  const imdbId = text(value.imdbId, 32);
  if (imdbId && /^tt\d{1,12}$/.test(imdbId)) media.imdbId = imdbId;
  const title = text(value.title);
  if (title) media.title = title;
  if (value.season !== undefined && value.season !== null) {
    if (!wholeNumber(value.season, 0)) return null;
    media.season = value.season;
  }
  if (value.episode !== undefined && value.episode !== null) {
    if (!wholeNumber(value.episode, 0)) return null;
    media.episode = value.episode;
  }
  // An episode needs both numbers; a film has neither (as the server checks).
  if ((media.season === undefined) !== (media.episode === undefined)) return null;
  if (media.mediaType === "movie" && media.season !== undefined) return null;
  const episodeTitle = text(value.episodeTitle);
  if (episodeTitle) media.episodeTitle = episodeTitle;
  const posterUrl = httpUrl(value.posterUrl);
  if (posterUrl) media.posterUrl = posterUrl;
  const backdropUrl = httpUrl(value.backdropUrl);
  if (backdropUrl) media.backdropUrl = backdropUrl;
  return media;
}

function stringRecord(value: unknown): Record<string, string> | undefined {
  if (!isObject(value)) return undefined;
  const entries = Object.entries(value).filter((entry): entry is [string, string] => typeof entry[1] === "string");
  return entries.length ? Object.fromEntries(entries) : undefined;
}

function validStream(value: unknown): RemoteStream | null {
  if (!isObject(value) || typeof value.url !== "string" || value.url.length > MAX_URL) return null;
  const stream: RemoteStream = { url: value.url };
  for (const key of ["source", "addonId", "addonName", "quality", "size", "infoHash"] as const) {
    const entry = text(value[key]);
    if (entry) stream[key] = entry;
  }
  if (wholeNumber(value.fileIdx, 0)) stream.fileIdx = value.fileIdx;
  if (isObject(value.behaviorHints)) {
    const hints = value.behaviorHints;
    const behaviorHints: NonNullable<RemoteStream["behaviorHints"]> = {};
    if (typeof hints.notWebReady === "boolean") behaviorHints.notWebReady = hints.notWebReady;
    const filename = text(hints.filename);
    if (filename) behaviorHints.filename = filename;
    const bingeGroup = text(hints.bingeGroup);
    if (bingeGroup) behaviorHints.bingeGroup = bingeGroup;
    if (isObject(hints.proxyHeaders)) {
      const request = stringRecord(hints.proxyHeaders.request);
      behaviorHints.proxyHeaders = request ? { request } : {};
    }
    stream.behaviorHints = behaviorHints;
  }
  if (Array.isArray(value.subtitles)) {
    stream.subtitles = value.subtitles.slice(0, MAX_SUBTITLES).flatMap((entry) => {
      if (!isObject(entry)) return [];
      const url = httpUrl(entry.url);
      const lang = text(entry.lang, 64);
      if (!url || !lang) return [];
      const label = text(entry.label, 200);
      return [label ? { url, lang, label } : { url, lang }];
    });
  }
  return stream;
}

/** A command as the protocol allows it, cleaned of unknown fields; null when invalid. */
export function validateRemoteCommand(value: unknown): RemoteCommand | null {
  if (!isObject(value)) return null;
  switch (value.type) {
    case "play": case "pause": case "toggle": case "next": case "close":
      return { type: value.type };
    case "seek":
      return finite(value.positionSeconds) && value.positionSeconds >= 0 ? { type: "seek", positionSeconds: value.positionSeconds } : null;
    case "seekBy":
      return finite(value.deltaSeconds) && value.deltaSeconds >= -3600 && value.deltaSeconds <= 3600 ? { type: "seekBy", deltaSeconds: value.deltaSeconds } : null;
    case "volume":
      return finite(value.level) && value.level >= 0 && value.level <= 1 ? { type: "volume", level: value.level } : null;
    case "mute":
      return typeof value.muted === "boolean" ? { type: "mute", muted: value.muted } : null;
    case "subtitle":
      if (value.trackId === null) return { type: "subtitle", trackId: null };
      return typeof value.trackId === "string" && value.trackId && value.trackId.length <= MAX_TRACK_ID ? { type: "subtitle", trackId: value.trackId } : null;
    case "audio":
      return typeof value.trackId === "string" && value.trackId && value.trackId.length <= MAX_TRACK_ID ? { type: "audio", trackId: value.trackId } : null;
    case "playMedia": {
      const media = validMedia(value.media);
      if (!media) return null;
      const command: Extract<RemoteCommand, { type: "playMedia" }> = { type: "playMedia", media };
      if (value.stream !== undefined && value.stream !== null) {
        const stream = validStream(value.stream);
        if (!stream) return null;
        command.stream = stream;
      }
      if (value.startPositionSeconds !== undefined && value.startPositionSeconds !== null) {
        if (!finite(value.startPositionSeconds) || value.startPositionSeconds < 0) return null;
        command.startPositionSeconds = value.startPositionSeconds;
      }
      const profileId = text(value.profileId, 200);
      if (profileId) command.profileId = profileId;
      return command;
    }
    default:
      return null;
  }
}

/**
 * An SSE `command` event's data. commandId is needed to acknowledge at all:
 * without one the envelope is dropped; with one but a bad command, the
 * receiver acknowledges invalid_command.
 */
export function parseCommandEnvelope(data: string): { commandId: string; envelope: RemoteCommandEnvelope | null } | null {
  let value: unknown;
  try { value = JSON.parse(data); } catch { return null; }
  if (!isObject(value) || typeof value.commandId !== "string" || !value.commandId || value.commandId.length > 200) return null;
  const command = validateRemoteCommand(value.command);
  if (!command) return { commandId: value.commandId, envelope: null };
  const from = isObject(value.from) ? { deviceId: text(value.from.deviceId, 64), name: text(value.from.name, 200) } : undefined;
  return {
    commandId: value.commandId,
    envelope: { commandId: value.commandId, command, from, sentAt: finite(value.sentAt) ? value.sentAt : Date.now() }
  };
}

const LOOPBACK_HOST = /^(?:localhost|.+\.localhost|127(?:\.\d{1,3}){3}|0\.0\.0\.0|10\.0\.2\.2|\[::1?\]|\[::ffff:127(?:\.\d{1,3}){3}\]|\[::ffff:7f[0-9a-f]{2}:[0-9a-f]{1,4}\])$/i;

/**
 * Whether this browser can play the phone's exact source: an http(s) URL (not
 * a magnet or a bare info hash), no request headers it must send, and not a
 * loopback or emulator address that means the phone itself.
 */
export function isBrowserPlayableRemoteStream(stream: RemoteStream | null | undefined): boolean {
  if (!stream || typeof stream.url !== "string" || !stream.url) return false;
  let url: URL;
  try { url = new URL(stream.url); } catch { return false; }
  if (url.protocol !== "http:" && url.protocol !== "https:") return false;
  const request = stream.behaviorHints?.proxyHeaders?.request;
  if (request && Object.keys(request).length > 0) return false;
  return !LOOPBACK_HOST.test(url.hostname);
}

/** The phone's source in this app's shape. */
export function remoteStreamToSource(stream: RemoteStream): StreamSource {
  const subtitles: SubtitleTrack[] = (stream.subtitles ?? []).map((subtitle) => ({ id: subtitle.url, url: subtitle.url, lang: subtitle.lang, label: subtitle.label ?? subtitle.lang }));
  const hints = stream.behaviorHints;
  return {
    source: stream.source ?? stream.behaviorHints?.filename ?? stream.addonName ?? "Phone",
    addonName: stream.addonName ?? "",
    ...(stream.addonId ? { addonId: stream.addonId } : {}),
    ...(stream.quality ? { quality: stream.quality } : {}),
    ...(stream.size ? { size: stream.size } : {}),
    url: stream.url,
    ...(stream.infoHash ? { infoHash: stream.infoHash } : {}),
    ...(stream.fileIdx !== undefined ? { fileIdx: stream.fileIdx } : {}),
    ...(hints ? { behaviorHints: {
      ...(hints.notWebReady !== undefined ? { notWebReady: hints.notWebReady } : {}),
      ...(hints.bingeGroup ? { bingeGroup: hints.bingeGroup } : {}),
      ...(hints.filename ? { filename: hints.filename } : {})
    } } : {}),
    ...(subtitles.length ? { subtitles } : {})
  };
}

/** What openDetails needs to open the title (TMDB id as the item id). */
export function remoteMediaToItem(media: RemoteMedia, startPositionSeconds?: number): MediaItem {
  const episode = media.mediaType === "tv" && media.season !== undefined && media.episode !== undefined;
  return {
    id: media.tmdbId,
    tmdbId: media.tmdbId,
    mediaType: media.mediaType,
    title: media.title ?? "",
    imdbId: media.imdbId ?? null,
    ...(media.posterUrl ? { image: media.posterUrl } : {}),
    ...(media.backdropUrl ? { backdrop: media.backdropUrl } : {}),
    ...(episode ? { seasonNumber: media.season, episodeNumber: media.episode, episodeTitle: media.episodeTitle ?? null } : {}),
    ...(startPositionSeconds && startPositionSeconds > 0 ? { resumePositionSeconds: startPositionSeconds } : {})
  };
}

export type PlayMediaCommand = Extract<RemoteCommand, { type: "playMedia" }>;

export type PlayMediaPlan =
  | { ok: false; error: RemoteAckError }
  | {
      ok: true;
      /** Open this profile first: none was chosen in the tab (null: keep the active one). */
      switchTo: Profile | null;
      /** The profile the title plays on: its kids gate applies. */
      profile: Profile;
      mode: "exact" | "auto";
      item: MediaItem;
      /** The phone's source, when mode is "exact". */
      stream: StreamSource | null;
      /** The phone's resume point; undefined = this tab's own Continue Watching. */
      resumeSeconds?: number;
    };

/**
 * Profile and source decisions for playMedia (REMOTE-CONTROL.md):
 * - a tab with a profile in use only plays for a phone on that same profile, else
 *   different_profile: a title never moves from one profile to another;
 * - a tab with no profile chosen yet opens the phone's profile, unless it is PIN-locked
 *   (profile_locked) or does not exist here (no_profile);
 * - the phone's exact source when the browser can play it, else this tab picks ("auto").
 */
export function planPlayMedia(input: { command: PlayMediaCommand; profiles: Profile[]; activeProfile: Profile | null; inApp: boolean }): PlayMediaPlan {
  const { command, profiles, activeProfile, inApp } = input;
  let switchTo: Profile | null = null;
  let profile: Profile;
  if (activeProfile && inApp) {
    // Also refuses a phone that names no profile: it cannot be shown to be the same one.
    if (command.profileId !== activeProfile.id) return { ok: false, error: "different_profile" };
    profile = activeProfile;
  } else {
    const requested = command.profileId ? profiles.find((candidate) => candidate.id === command.profileId) : undefined;
    if (!requested) return { ok: false, error: "no_profile" };
    if (requested.isLocked && requested.pin) return { ok: false, error: "profile_locked" };
    switchTo = requested;
    profile = requested;
  }
  const { media } = command;
  const namesEpisode = media.mediaType === "movie" || (media.season !== undefined && media.episode !== undefined);
  const exact = Boolean(command.stream) && namesEpisode && isBrowserPlayableRemoteStream(command.stream);
  return {
    ok: true,
    switchTo,
    profile,
    mode: exact ? "exact" : "auto",
    item: remoteMediaToItem(media, command.startPositionSeconds),
    stream: exact && command.stream ? remoteStreamToSource(command.stream) : null,
    ...(command.startPositionSeconds !== undefined ? { resumeSeconds: command.startPositionSeconds } : {})
  };
}

/** Transport commands go to the open player; playMedia is the host's. */
export function transportActionFor(command: RemoteCommand): PlayerTransportAction | null {
  return command.type === "playMedia" ? null : command;
}

export function ackFromTransport(result: PlayerTransportResult): RemoteCommandAck {
  return result.ok ? { ok: true } : { ok: false, error: result.error, ...(result.message ? { message: result.message } : {}) };
}

export type RemoteCommandHandlers = {
  enabled: () => boolean;
  transport: (action: PlayerTransportAction) => PlayerTransportResult;
  playMedia: (command: PlayMediaCommand, envelope: RemoteCommandEnvelope) => Promise<RemoteCommandAck>;
};

/** Run one command and say how it went. Never throws. */
export async function runRemoteCommand(envelope: RemoteCommandEnvelope | null, handlers: RemoteCommandHandlers): Promise<RemoteCommandAck> {
  if (!envelope) return { ok: false, error: "invalid_command" };
  if (!handlers.enabled()) return { ok: false, error: "disabled" };
  try {
    const action = transportActionFor(envelope.command);
    if (action) return ackFromTransport(handlers.transport(action));
    return await handlers.playMedia(envelope.command as PlayMediaCommand, envelope);
  } catch (error) {
    const message = typeof (error as { message?: unknown } | null)?.message === "string" ? (error as { message: string }).message.slice(0, 200) : "";
    return { ok: false, error: "failed", ...(message ? { message } : {}) };
  }
}
