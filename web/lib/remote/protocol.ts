// Remote control: the messages a phone (controller) and a browser tab (receiver)
// exchange through a self-hosted server's /api/remote/* routes. The full contract,
// including the routes, is in web/docs/REMOTE-CONTROL.md; the Android client mirrors it.
// Change both sides together.

export const REMOTE_PROTOCOL_VERSION = 1;

/** What to play: TMDB identity. season/episode are TMDB numbering. */
export type RemoteMedia = {
  tmdbId: number;
  mediaType: "movie" | "tv";
  imdbId?: string;
  title?: string;
  season?: number;
  episode?: number;
  episodeTitle?: string;
  posterUrl?: string;
  backdropUrl?: string;
};

export type RemoteSubtitle = { url: string; lang: string; label?: string };

/** One exact source the phone chose. The receiver may refuse it and pick its own. */
export type RemoteStream = {
  url: string;
  source?: string;
  addonId?: string;
  addonName?: string;
  quality?: string;
  size?: string;
  infoHash?: string;
  fileIdx?: number;
  behaviorHints?: {
    notWebReady?: boolean;
    filename?: string;
    bingeGroup?: string;
    proxyHeaders?: { request?: Record<string, string> };
  };
  subtitles?: RemoteSubtitle[];
};

export type RemoteCommand =
  | { type: "play" }
  | { type: "pause" }
  | { type: "toggle" }
  | { type: "seek"; positionSeconds: number }
  | { type: "seekBy"; deltaSeconds: number }
  | { type: "volume"; level: number }
  | { type: "mute"; muted: boolean }
  | { type: "subtitle"; trackId: string | null }
  | { type: "audio"; trackId: string }
  | { type: "next" }
  | { type: "close" }
  | {
      type: "playMedia";
      media: RemoteMedia;
      stream?: RemoteStream;
      startPositionSeconds?: number;
      profileId?: string;
    };

export type RemoteCommandType = RemoteCommand["type"];

export const REMOTE_COMMAND_TYPES: readonly RemoteCommandType[] = [
  "play", "pause", "toggle", "seek", "seekBy", "volume", "mute",
  "subtitle", "audio", "next", "close", "playMedia"
];

/** The `platform` the Android app reports on a TV. */
export const TV_PLATFORM = "android-tv";

export type RemoteTrack = { id: string; label: string; lang?: string };

export type RemotePlayerState = "idle" | "loading" | "playing" | "paused" | "buffering" | "ended" | "error";

export type RemotePlayerStatus = {
  state: RemotePlayerState;
  media?: RemoteMedia;
  positionSeconds?: number;
  durationSeconds?: number;
  volume?: number;
  muted?: boolean;
  subtitleTracks?: RemoteTrack[];
  activeSubtitleId?: string | null;
  audioTracks?: RemoteTrack[];
  activeAudioId?: string | null;
  canNext?: boolean;
  /** The browser refused to start playback without a click in that tab. */
  playBlocked?: boolean;
  streamLabel?: string;
  profileName?: string;
  error?: string;
  updatedAt: number;
};

/** A receiver as controllers see it in GET /api/remote/devices. */
export type RemoteDeviceSummary = {
  deviceId: string;
  name: string;
  /** A browser tab, or the ARVIO app on a TV. */
  kind: "web" | "tv";
  platform?: string;
  online: boolean;
  lastSeenAt: number;
  /** The profile in use in the tab commands go to; null when none is open there. */
  profileId: string | null;
  status: RemotePlayerStatus | null;
};

export type RemoteCommandAck = {
  ok: boolean;
  /** For playMedia: "exact" played the phone's stream, "auto" let this device pick a source. */
  mode?: "exact" | "auto";
  error?: RemoteAckError;
  message?: string;
};

export type RemoteAckError =
  | "no_profile"
  | "profile_locked"
  | "different_profile"
  | "kids_blocked"
  | "not_playing"
  | "unsupported"
  | "disabled"
  /** A TV app that is closed and not allowed to open itself. */
  | "cannot_open"
  | "invalid_command"
  | "failed";

/** Server -> receiver, on GET /api/remote/events (SSE `event: command`). */
export type RemoteCommandEnvelope = {
  commandId: string;
  command: RemoteCommand;
  from?: { deviceId?: string; name?: string };
  sentAt: number;
};

export const REMOTE_LIMITS = {
  maxBodyBytes: 64 * 1024,
  maxDevices: 50,
  maxConnectionsPerDevice: 8,
  maxNameLength: 60,
  heartbeatMs: 15_000,
  ackTimeoutMs: 5_000,
  /** A receiver with no connection for this long is dropped from the list. */
  offlineRetentionMs: 10 * 60_000,
  deviceIdPattern: /^[A-Za-z0-9_-]{8,64}$/
} as const;
