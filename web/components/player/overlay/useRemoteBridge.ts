// Part of the player overlay (see components/player/PlayerOverlay.tsx).
// Phone remote control (lib/remote): takes transport commands from the
// player-command bus and describes the player for status posts. Everything
// here goes through the player's own controls; fullscreen is never touched.
import { useEffect, useRef, type RefObject } from "react";
import { attachPlayerSnapshot, notifyPlayerSnapshot, PLAYER_COMMAND_EVENT, type PlayerCommandDetail, type PlayerSnapshot, type PlayerTransportAction, type PlayerTransportResult } from "@/lib/playerCommands";
import type { PlaybackHandle, PlaybackTracks } from "@/lib/player";
import type { RemuxAudioTrack } from "@/lib/remux";
import type { MediaItem, StreamSource } from "@/lib/types";
import { subtitleLanguageLabel } from "@/lib/playerSubtitles";
import { activeAudioIdFor, activeSubtitleIdFor, audioTracksFor, playerStateFor, remoteMediaFor, resolveAudioId, resolveSubtitleId, subtitleTracksFor } from "@/lib/remote/status";

export type RemoteBridgeInput = {
  videoRef: RefObject<HTMLVideoElement | null>;
  transportRef: RefObject<PlaybackHandle | null>;
  stream: StreamSource;
  item: MediaItem | null;
  selectedEpisode: { season: number; episode: number } | null;
  title: string;
  liveTv: boolean;
  canAdvance: boolean;
  booted: boolean;
  playing: boolean;
  buffering: boolean;
  error: boolean;
  errorDetail: string;
  ended: boolean;
  playBlocked: boolean;
  volume: number;
  muted: boolean;
  activeSubtitle: number;
  embeddedTracks: TextTrack[];
  embeddedChoice: TextTrack | null;
  selectSubtitle: (index: number) => void;
  selectEmbedded: (track: TextTrack) => void;
  transportTracks: PlaybackTracks;
  remuxTracks: RemuxAudioTrack[];
  remuxAudioIndex: number;
  switchRemuxAudio: (index: number) => void;
  togglePlay: () => void;
  seekBy: (delta: number) => void;
  flashControls: () => void;
  playNextNow: () => void;
  onClose: () => void;
};

function snapshotOf(input: RemoteBridgeInput): PlayerSnapshot {
  const video = input.videoRef.current;
  const offset = input.stream.playbackSession?.startOffset ?? 0;
  const external = input.stream.subtitles ?? [];
  const position = video && video.readyState >= 1 && Number.isFinite(video.currentTime) ? video.currentTime + offset : input.stream.resumePositionSeconds ?? 0;
  const duration = video && Number.isFinite(video.duration) && video.duration > 0 ? video.duration + offset : 0;
  return {
    state: playerStateFor(input),
    positionSeconds: position,
    durationSeconds: input.liveTv ? 0 : duration,
    volume: input.volume,
    muted: input.muted,
    subtitleTracks: subtitleTracksFor(external, input.embeddedTracks, subtitleLanguageLabel),
    activeSubtitleId: activeSubtitleIdFor({ activeIndex: input.activeSubtitle, external, embeddedIndex: input.embeddedChoice ? input.embeddedTracks.indexOf(input.embeddedChoice) : -1 }),
    audioTracks: audioTracksFor(input.transportTracks, input.remuxTracks),
    activeAudioId: activeAudioIdFor(input.transportTracks, input.remuxAudioIndex),
    canNext: input.canAdvance && !input.liveTv,
    playBlocked: input.playBlocked,
    liveTv: input.liveTv,
    streamLabel: input.liveTv ? undefined : [input.stream.quality, input.stream.addonName || input.stream.source].filter(Boolean).join(" · "),
    error: input.error ? input.errorDetail || "Playback failed" : undefined,
    media: remoteMediaFor(input.item, input.selectedEpisode, input.liveTv),
    title: input.title
  };
}

const unsupported: PlayerTransportResult = { ok: false, error: "unsupported" };
const unknownTrack: PlayerTransportResult = { ok: false, error: "invalid_command", message: "unknown_track" };

/** One transport command against the open player. Exported for tests of the mapping. */
export function runTransport(input: RemoteBridgeInput, action: PlayerTransportAction): PlayerTransportResult {
  const video = input.videoRef.current;
  if (!video) return { ok: false, error: "not_playing" };
  switch (action.type) {
    case "play":
      if (video.paused || video.ended) input.togglePlay();
      return { ok: true };
    case "pause":
      if (!video.paused) { video.pause(); input.flashControls(); }
      return { ok: true };
    case "toggle":
      input.togglePlay();
      return { ok: true };
    case "seek": {
      if (input.liveTv) return unsupported;
      const offset = input.stream.playbackSession?.startOffset ?? 0;
      const end = Number.isFinite(video.duration) && video.duration > 0 ? video.duration : Infinity;
      video.currentTime = Math.max(0, Math.min(end, action.positionSeconds - offset));
      input.flashControls();
      return { ok: true };
    }
    case "seekBy":
      if (input.liveTv) return unsupported;
      input.seekBy(action.deltaSeconds);
      return { ok: true };
    case "volume":
      video.volume = action.level;
      if (action.level > 0 && video.muted) video.muted = false;
      return { ok: true };
    case "mute":
      video.muted = action.muted;
      return { ok: true };
    case "subtitle": {
      const target = resolveSubtitleId(action.trackId, input.stream.subtitles ?? [], input.embeddedTracks.length);
      if (!target) return unknownTrack;
      if (target.kind === "off") input.selectSubtitle(-1);
      else if (target.kind === "external") input.selectSubtitle(target.index);
      else input.selectEmbedded(input.embeddedTracks[target.index]);
      return { ok: true };
    }
    case "audio": {
      const target = resolveAudioId(action.trackId, input.transportTracks, input.remuxTracks);
      if (!target) return unknownTrack;
      if (target.kind === "remux") { input.switchRemuxAudio(target.index); return { ok: true }; }
      return input.transportRef.current?.selectAudioTrack(target.id) ? { ok: true } : { ok: false, error: "failed" };
    }
    case "next":
      if (!input.canAdvance || input.liveTv) return unsupported;
      input.playNextNow();
      return { ok: true };
    case "close":
      input.onClose();
      return { ok: true };
    default:
      return { ok: false, error: "invalid_command" };
  }
}

export function useRemoteBridge(input: RemoteBridgeInput) {
  const latest = useRef(input);
  latest.current = input;

  useEffect(() => attachPlayerSnapshot(() => snapshotOf(latest.current)), []);

  useEffect(() => {
    const onCommand = (event: Event) => {
      const detail = (event as CustomEvent<PlayerCommandDetail>).detail;
      if (!detail || detail.command !== "transport") return;
      event.preventDefault();
      detail.result = runTransport(latest.current, detail.action);
    };
    window.addEventListener(PLAYER_COMMAND_EVENT, onCommand);
    return () => window.removeEventListener(PLAYER_COMMAND_EVENT, onCommand);
  }, []);

  // What a remote shows changed: let the receiver post it (position is polled).
  const embeddedIndex = input.embeddedChoice ? input.embeddedTracks.indexOf(input.embeddedChoice) : -1;
  const signature = [
    playerStateFor(input), input.volume, input.muted, input.playBlocked, input.canAdvance, input.error,
    input.stream.url, input.item?.id, input.selectedEpisode?.season, input.selectedEpisode?.episode,
    input.activeSubtitle, embeddedIndex, input.stream.subtitles?.length ?? 0, input.embeddedTracks.length,
    input.transportTracks.audioTracks.length, input.transportTracks.selectedAudioTrackId, input.remuxTracks.length, input.remuxAudioIndex
  ].join("|");
  useEffect(() => { notifyPlayerSnapshot(); }, [signature]);
}
