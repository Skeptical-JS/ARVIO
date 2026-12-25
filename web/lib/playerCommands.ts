// Commands into the player, and what the player reports back out.
//
// Panel commands (controller → player). The gamepad layer (lib/gamepadNav.ts)
// emits these as a cancelable window CustomEvent so the player can react
// without knowing about controllers:
//
//   window.addEventListener(PLAYER_COMMAND_EVENT, (event) => {
//     const detail = (event as CustomEvent<PlayerCommandDetail>).detail;
//     if (detail.command === "subtitles") { openPanel("subtitles"); event.preventDefault(); }
//   });
//
// A listener that handles the command calls preventDefault(). When nobody
// does, the emitter falls back to the player's existing keyboard shortcut
// ("c" subtitles, "s" sources), so the mapping works before and after the
// player adopts the event.
//
// Transport commands (phone remote → player, see lib/remote). Same event,
// command "transport": the open player handles it synchronously, calls
// preventDefault() and writes `result` on the detail, so the sender knows
// whether a player took it. No listener means no player is open.
//
// Snapshot (player → outside). The open player attaches a function that
// describes its state and calls notifyPlayerSnapshot() when something a remote
// shows changes (state, tracks, volume). Position is read on demand.

import type { RemoteCommand, RemotePlayerState, RemoteTrack } from "./remote/protocol";

export const PLAYER_COMMAND_EVENT = "arvio:player-command";

export type PlayerCommand = "subtitles" | "sources";

/** Remote transport commands: every RemoteCommand except opening a title. */
export type PlayerTransportAction = Exclude<RemoteCommand, { type: "playMedia" }>;

export type PlayerTransportResult =
  | { ok: true }
  | { ok: false; error: "not_playing" | "unsupported" | "invalid_command" | "failed"; message?: string };

export type PlayerTransportDetail = { command: "transport"; action: PlayerTransportAction; result?: PlayerTransportResult };

export type PlayerCommandDetail = { command: PlayerCommand } | PlayerTransportDetail;

const FALLBACK_KEY: Record<PlayerCommand, string> = { subtitles: "c", sources: "s" };

/** Emit a player command; returns true when a listener handled it. */
export function dispatchPlayerCommand(command: PlayerCommand): boolean {
  const event = new CustomEvent<PlayerCommandDetail>(PLAYER_COMMAND_EVENT, { detail: { command }, cancelable: true });
  window.dispatchEvent(event);
  if (event.defaultPrevented) return true;
  const target = document.activeElement instanceof HTMLElement ? document.activeElement : document.body;
  target.dispatchEvent(new KeyboardEvent("keydown", { key: FALLBACK_KEY[command], bubbles: true, cancelable: true }));
  return false;
}

/** Send a transport command to the open player. Without one: not_playing. */
export function dispatchPlayerTransport(action: PlayerTransportAction): PlayerTransportResult {
  if (typeof window === "undefined") return { ok: false, error: "not_playing" };
  const detail: PlayerTransportDetail = { command: "transport", action };
  const event = new CustomEvent<PlayerCommandDetail>(PLAYER_COMMAND_EVENT, { detail, cancelable: true });
  window.dispatchEvent(event);
  if (!event.defaultPrevented) return { ok: false, error: "not_playing" };
  return detail.result ?? { ok: true };
}

/** What the open player reports about itself (the remote adds media and profile). */
export type PlayerSnapshot = {
  state: RemotePlayerState;
  positionSeconds: number;
  durationSeconds: number;
  volume: number;
  muted: boolean;
  subtitleTracks: RemoteTrack[];
  activeSubtitleId: string | null;
  audioTracks: RemoteTrack[];
  activeAudioId: string | null;
  canNext: boolean;
  playBlocked: boolean;
  liveTv: boolean;
  streamLabel?: string;
  error?: string;
  /** TMDB identity of what plays (null for Live TV and items without one). */
  media: { tmdbId: number; mediaType: "movie" | "tv"; imdbId?: string; title?: string; season?: number; episode?: number; episodeTitle?: string; posterUrl?: string; backdropUrl?: string } | null;
  title: string;
};

let snapshotSource: (() => PlayerSnapshot) | null = null;
const snapshotListeners = new Set<() => void>();

/** The open player registers its snapshot; the returned function detaches it. */
export function attachPlayerSnapshot(source: () => PlayerSnapshot): () => void {
  snapshotSource = source;
  notifyPlayerSnapshot();
  return () => {
    if (snapshotSource !== source) return;
    snapshotSource = null;
    notifyPlayerSnapshot();
  };
}

/** The open player's state now, or null when no player is open. */
export function readPlayerSnapshot(): PlayerSnapshot | null {
  try { return snapshotSource ? snapshotSource() : null; } catch { return null; }
}

export function notifyPlayerSnapshot() {
  for (const listener of [...snapshotListeners]) {
    try { listener(); } catch { /* one listener must not stop the others */ }
  }
}

export function subscribePlayerSnapshot(listener: () => void): () => void {
  snapshotListeners.add(listener);
  return () => { snapshotListeners.delete(listener); };
}
