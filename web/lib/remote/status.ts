// Remote control: the player's state in protocol form (RemotePlayerStatus),
// with track ids that stay the same while a source plays. Pure.
//
// Track ids:
//   subtitles  "x:<hash of the subtitle URL>"  an addon / phone subtitle file
//              "e:<n>"                         the n-th text track inside the media
//   audio      "t:<engine id>"                 a track hls.js / dash.js / the browser exposes
//              "r:<n>"                         stream n of the file (in-browser conversion)

import type { PlaybackTracks } from "../player";
import type { RemuxAudioTrack } from "../remuxProtocol";
import type { PlayerSnapshot } from "../playerCommands";
import type { MediaItem, SubtitleTrack } from "../types";
import type { RemoteMedia, RemotePlayerState, RemotePlayerStatus, RemoteTrack } from "./protocol";

export const MAX_REMOTE_TRACKS = 80;
/** Labels and titles stay well under the server's 300 characters. */
const MAX_LABEL = 200;
/** The server accepts positions up to a week. */
const MAX_SECONDS = 7 * 24 * 60 * 60;

/** FNV-1a, 32 bit, as 8 hex digits: short and stable for a URL. */
export function shortHash(value: string): string {
  let hash = 0x811c9dc5;
  for (let index = 0; index < value.length; index += 1) {
    hash ^= value.charCodeAt(index);
    hash = Math.imul(hash, 0x01000193) >>> 0;
  }
  return hash.toString(16).padStart(8, "0");
}

export const externalSubtitleId = (url: string) => `x:${shortHash(url)}`;
export const embeddedSubtitleId = (index: number) => `e:${index}`;
export const transportAudioId = (id: string) => `t:${id}`;
export const remuxAudioId = (index: number) => `r:${index}`;

export type SubtitleTarget = { kind: "off" } | { kind: "external"; index: number } | { kind: "embedded"; index: number };
export type AudioTarget = { kind: "transport"; id: string } | { kind: "remux"; index: number };

/** Which subtitle a remote track id means for the subtitles shown now; null if none. */
export function resolveSubtitleId(trackId: string | null, external: Pick<SubtitleTrack, "url">[], embeddedCount: number): SubtitleTarget | null {
  if (trackId === null) return { kind: "off" };
  if (trackId.startsWith("x:")) {
    const index = external.findIndex((subtitle) => externalSubtitleId(subtitle.url) === trackId);
    return index >= 0 ? { kind: "external", index } : null;
  }
  const embedded = /^e:(\d{1,4})$/.exec(trackId);
  if (embedded) {
    const index = Number(embedded[1]);
    return index < embeddedCount ? { kind: "embedded", index } : null;
  }
  return null;
}

/** Which audio track a remote track id means; null if none. Disabled (lossless-only) remux tracks are not choosable. */
export function resolveAudioId(trackId: string, tracks: Pick<PlaybackTracks, "audioTracks">, remux: Pick<RemuxAudioTrack, "index" | "browserPlayable">[]): AudioTarget | null {
  if (trackId.startsWith("t:")) {
    const id = trackId.slice(2);
    return tracks.audioTracks.some((track) => track.id === id) ? { kind: "transport", id } : null;
  }
  const remuxMatch = /^r:(\d{1,4})$/.exec(trackId);
  if (remuxMatch) {
    const index = Number(remuxMatch[1]);
    return remux.some((track) => track.index === index && track.browserPlayable) ? { kind: "remux", index } : null;
  }
  return null;
}

type EmbeddedTextTrack = { label?: string; language?: string; kind?: string };

export function subtitleTracksFor(external: Pick<SubtitleTrack, "url" | "lang" | "label">[], embedded: EmbeddedTextTrack[], languageName: (code: string) => string = (code) => code): RemoteTrack[] {
  const tracks: RemoteTrack[] = [];
  const seen = new Set<string>();
  embedded.forEach((track, index) => {
    const language = track.language || "";
    const label = [track.label || (language ? languageName(language) : "") || `Track ${index + 1}`, "embedded"].join(" · ");
    tracks.push({ id: embeddedSubtitleId(index), label: label.slice(0, MAX_LABEL), ...(language ? { lang: language } : {}) });
  });
  for (const subtitle of external) {
    const id = externalSubtitleId(subtitle.url);
    if (seen.has(id)) continue;
    seen.add(id);
    const language = languageName(subtitle.lang) || subtitle.lang;
    const label = subtitle.label && subtitle.label !== subtitle.lang ? `${language} · ${subtitle.label}` : language;
    tracks.push({ id, label: label.slice(0, MAX_LABEL), ...(subtitle.lang ? { lang: subtitle.lang } : {}) });
  }
  return tracks.slice(0, MAX_REMOTE_TRACKS);
}

export function audioTracksFor(tracks: Pick<PlaybackTracks, "audioTracks">, remux: Pick<RemuxAudioTrack, "index" | "label" | "language" | "browserPlayable">[]): RemoteTrack[] {
  if (tracks.audioTracks.length) {
    return tracks.audioTracks.slice(0, MAX_REMOTE_TRACKS).map((track) => ({ id: transportAudioId(track.id), label: (track.label || track.language || "Audio").slice(0, MAX_LABEL), ...(track.language ? { lang: track.language } : {}) }));
  }
  return remux.filter((track) => track.browserPlayable).slice(0, MAX_REMOTE_TRACKS)
    .map((track) => ({ id: remuxAudioId(track.index), label: (track.label || track.language || "Audio").slice(0, MAX_LABEL), ...(track.language ? { lang: track.language } : {}) }));
}

export function activeSubtitleIdFor(input: { activeIndex: number; external: Pick<SubtitleTrack, "url">[]; embeddedIndex: number }): string | null {
  if (input.embeddedIndex >= 0) return embeddedSubtitleId(input.embeddedIndex);
  const subtitle = input.activeIndex >= 0 ? input.external[input.activeIndex] : undefined;
  return subtitle ? externalSubtitleId(subtitle.url) : null;
}

export function activeAudioIdFor(tracks: Pick<PlaybackTracks, "audioTracks" | "selectedAudioTrackId">, remuxIndex: number): string | null {
  if (tracks.audioTracks.length) return tracks.selectedAudioTrackId ? transportAudioId(tracks.selectedAudioTrackId) : null;
  return remuxIndex >= 0 ? remuxAudioId(remuxIndex) : null;
}

/** The player's state in the protocol's words. */
export function playerStateFor(input: { error: boolean; ended: boolean; booted: boolean; playing: boolean; buffering: boolean }): RemotePlayerState {
  if (input.error) return "error";
  if (input.ended) return "ended";
  if (!input.booted) return "loading";
  if (input.playing) return input.buffering ? "buffering" : "playing";
  return "paused";
}

/** TMDB identity of an item for the phone; null when it has none (home server only, addon-native, Live TV). */
export function remoteMediaFor(item: MediaItem | null, episode: { season: number; episode: number } | null, liveTv: boolean): RemoteMedia | null {
  if (!item || liveTv) return null;
  const tmdbId = item.tmdbId && item.tmdbId > 0 ? item.tmdbId : item.id > 0 && !item.isHomeServer && !item.addonNativeId ? item.id : 0;
  if (!tmdbId) return null;
  // Both numbers or neither (the server refuses half an episode); films have none.
  const season = item.mediaType === "tv" ? episode?.season ?? item.seasonNumber ?? null : null;
  const number = item.mediaType === "tv" ? episode?.episode ?? item.episodeNumber ?? null : null;
  const hasEpisode = season !== null && number !== null;
  const sameEpisode = hasEpisode && season === item.seasonNumber && number === item.episodeNumber;
  const httpUrl = (value: string | null | undefined) => value && /^https?:\/\//i.test(value) && value.length <= 8192 ? value : undefined;
  const posterUrl = httpUrl(item.image);
  const backdropUrl = httpUrl(item.backdrop);
  return {
    tmdbId,
    mediaType: item.mediaType,
    ...(item.imdbId && /^tt\d{1,12}$/.test(item.imdbId) ? { imdbId: item.imdbId } : {}),
    ...(item.title ? { title: item.title.slice(0, MAX_LABEL) } : {}),
    ...(hasEpisode ? { season, episode: number } : {}),
    ...(sameEpisode && item.episodeTitle ? { episodeTitle: item.episodeTitle.slice(0, MAX_LABEL) } : {}),
    ...(posterUrl ? { posterUrl } : {}),
    ...(backdropUrl ? { backdropUrl } : {})
  };
}

const round = (value: number) => Math.min(MAX_SECONDS, Math.max(0, Math.round(value * 10) / 10));

/** The status to post (null = no player open). */
export function remoteStatusFor(snapshot: PlayerSnapshot | null, profileName: string | null | undefined, now: number): RemotePlayerStatus | null {
  if (!snapshot) return null;
  return {
    state: snapshot.state,
    ...(snapshot.media ? { media: snapshot.media } : {}),
    positionSeconds: round(Number.isFinite(snapshot.positionSeconds) ? snapshot.positionSeconds : 0),
    ...(snapshot.durationSeconds > 0 && Number.isFinite(snapshot.durationSeconds) ? { durationSeconds: round(snapshot.durationSeconds) } : {}),
    volume: Number.isFinite(snapshot.volume) ? Math.max(0, Math.min(1, snapshot.volume)) : 1,
    muted: snapshot.muted,
    subtitleTracks: snapshot.subtitleTracks,
    activeSubtitleId: snapshot.activeSubtitleId,
    audioTracks: snapshot.audioTracks,
    activeAudioId: snapshot.activeAudioId,
    canNext: snapshot.canNext,
    playBlocked: snapshot.playBlocked,
    ...(snapshot.streamLabel ? { streamLabel: snapshot.streamLabel.slice(0, MAX_LABEL) } : {}),
    ...(profileName ? { profileName: profileName.slice(0, MAX_LABEL) } : {}),
    ...(snapshot.error ? { error: snapshot.error.slice(0, 300) } : {}),
    updatedAt: now
  };
}

/** Everything a remote shows except the clock: a change here is worth posting at once. */
export function statusSignature(status: RemotePlayerStatus | null): string {
  if (!status) return "null";
  const { positionSeconds: _position, updatedAt: _updatedAt, ...rest } = status;
  return JSON.stringify(rest);
}
