// Offline downloads in the ARVIO desktop app (../desktop). The app puts `arvioDesktop` on the
// page; in an ordinary browser it is missing and none of this shows.
//
// This side picks a source, resolves its direct link and gathers subtitles. The app itself does
// the transfer and plays the result without the server.
import { useSyncExternalStore } from "react";
import { fetchSubtitlesForItem, getStreamsProgressive } from "./addons";
import { chooseAutoplaySource, loadAutoplayPreference } from "./autoplaySelection";
import { verifyAutoplayCandidates } from "./autoplayVerify";
import { browserAutoplayCandidates } from "./browserAutoplay";
import { isDisabledTelegramSource } from "./config";
import { cachedDebridDirectUrl, parseDebridStream, resolveDebridDirectUrl } from "./debrid";
import { languageCode, sameLanguage } from "./languages";
import { fetchSubtitleText, groupSubtitles } from "./playerSubtitles";
import { premiumAllows } from "./premiumGate";
import { resolverSubtitleUrl } from "./resolver";
import { browserPlaybackTier } from "./sourceRank";
import { playbackPlan, streamTransport } from "./streamCompatibility";
import type { AppSettings, EpisodeInfo, InstalledAddon, MediaItem, StreamSource, SubtitleTrack } from "./types";

export type DesktopJob = {
  mediaType: "tv" | "movie"; tmdbId: string; title: string; year?: string;
  season?: number; episode?: number; episodeTitle?: string; overview?: string; poster?: string | null; still?: string | null;
  urls: string[]; headers?: Record<string, string>; source?: string; quality?: string;
  audioLanguage?: string; subtitleLanguage?: string; subtitles: Array<{ lang: string; label: string; text: string }>;
};
type AddResult = "added" | "exists" | "invalid" | "refused";
export type DesktopEntry = { mediaType: string; tmdbId: string; season: number | null; episode: number | null; status: string };
type DesktopBridge = { version: number; add(job: DesktopJob): Promise<AddResult>; list(): Promise<DesktopEntry[]>; openLibrary(): Promise<void> };

export function desktopBridge(): DesktopBridge | null {
  return typeof window === "undefined" ? null : (window as unknown as { arvioDesktop?: DesktopBridge }).arvioDesktop ?? null;
}

const never = () => () => undefined;
/** True inside the desktop app. False while rendering on the server, so hydration matches. */
export function useDesktopDownloads() {
  return useSyncExternalStore(never, () => desktopBridge() !== null, () => false);
}

/** One whole file over HTTP. Playlists, provider conversions and Telegram streams can't be saved. */
export function isDownloadable(stream: StreamSource) {
  return Boolean(stream.url && /^https?:\/\//i.test(stream.url)) && !isDisabledTelegramSource(stream)
    && streamTransport(stream) === "file" && !stream.transcoded && playbackPlan(stream).method !== "transcode";
}

const SUBTITLES_PER_LANGUAGE = 2;

/** The best few files in the viewer's subtitle languages and English. */
export function pickSubtitles(subtitles: SubtitleTrack[], settings: Pick<AppSettings, "defaultSubtitle" | "secondarySubtitle">, releaseName?: string | null) {
  const wanted = [settings.defaultSubtitle, settings.secondarySubtitle, "en"].map((value) => languageCode(value)).filter(Boolean);
  const groups = groupSubtitles(subtitles, { preferred: settings.defaultSubtitle, releaseName });
  return groups.filter((group) => {
    const first = subtitles[group.choices[0].index];
    return wanted.some((code) => sameLanguage(languageCode(first.lang || first.label), code));
  }).map((group) => ({ language: group.language, tracks: group.choices.map((choice) => subtitles[choice.index]) }));
}

async function collectSubtitles(subtitles: SubtitleTrack[], settings: AppSettings, releaseName?: string | null) {
  const saved: DesktopJob["subtitles"] = [];
  for (const { language, tracks } of pickSubtitles(subtitles, settings, releaseName)) {
    let count = 0;
    // A file that fails to load is replaced by the next best one.
    for (const track of tracks.slice(0, 6)) {
      if (count >= SUBTITLES_PER_LANGUAGE) break;
      try {
        const text = await fetchSubtitleText(resolverSubtitleUrl(track.url), AbortSignal.timeout(15_000));
        saved.push({ lang: languageCode(track.lang || track.label) || "und", label: count ? `${language} ${count + 1}` : language, text });
        count += 1;
      } catch { /* try the next */ }
    }
  }
  return saved;
}

/** The links to try, best first: the resolved file, then the addon's own link, which makes a fresh one. */
async function downloadUrls(stream: StreamSource) {
  const original = stream.originalUrl ?? stream.url!;
  const debrid = parseDebridStream(original);
  const direct = !debrid ? stream.url! : cachedDebridDirectUrl(original) ?? await Promise.race([
    resolveDebridDirectUrl(debrid).then((result) => result?.url ?? null).catch(() => null),
    new Promise<null>((resolve) => setTimeout(() => resolve(null), 20_000))
  ]);
  return [...new Set([direct, original].filter((url): url is string => Boolean(url)))];
}

export type DownloadTarget = { item: MediaItem; season?: number; episode?: number; details?: Pick<EpisodeInfo, "name" | "overview" | "still"> | null };

/** Hand one chosen source to the app. Returns the message to show. */
export async function downloadToDesktop(target: DownloadTarget, stream: StreamSource, addons: InstalledAddon[], settings: AppSettings): Promise<AddResult | "unsupported"> {
  const bridge = desktopBridge();
  if (!bridge || !isDownloadable(stream)) return "unsupported";
  const { item, season, episode, details } = target;
  const [urls, found] = await Promise.all([
    downloadUrls(stream),
    fetchSubtitlesForItem(addons, item, season, episode).catch(() => [])
  ]);
  const releaseName = stream.behaviorHints?.filename ?? stream.source;
  const subtitles = await collectSubtitles([...(stream.subtitles ?? []), ...found], settings, releaseName);
  const off = !languageCode(settings.defaultSubtitle);
  return bridge.add({
    mediaType: item.mediaType === "tv" ? "tv" : "movie", tmdbId: String(item.tmdbId ?? item.id), title: item.title, year: item.year ? String(item.year) : "",
    season, episode, episodeTitle: details?.name, overview: details?.overview ?? item.overview, poster: absolute(item.image), still: absolute(details?.still),
    urls, headers: stream.behaviorHints?.proxyHeaders?.request ?? {}, source: stream.source, quality: stream.quality,
    audioLanguage: settings.secondaryAudioLanguage ? `${settings.audioLanguage || ""},${settings.secondaryAudioLanguage}` : settings.audioLanguage,
    subtitleLanguage: off ? "" : languageCode(settings.defaultSubtitle), subtitles
  });
}

function absolute(url: string | null | undefined) {
  if (!url) return null;
  try { return new URL(url, window.location.href).href; } catch { return null; }
}

/** Find the source Play would use, among those that can be saved. */
async function findSource(target: DownloadTarget, addons: InstalledAddon[]) {
  let rows: StreamSource[] = [];
  let searching = true;
  const search = getStreamsProgressive(addons, target.item, target.season, target.episode, (streams) => { rows = streams; })
    .then((streams) => { rows = streams; }).catch(() => undefined).finally(() => { searching = false; });
  const choice = await chooseAutoplaySource({
    candidates: () => browserAutoplayCandidates(rows).filter(isDownloadable),
    searching: () => searching,
    preference: loadAutoplayPreference(),
    isDebrid: (stream) => Boolean(parseDebridStream(stream.originalUrl ?? stream.url)),
    methodOf: (stream) => String(browserPlaybackTier(stream)),
    verify: verifyAutoplayCandidates,
    maxWaitMs: 30_000
  });
  void search;
  return choice.stream;
}

let preparing = false;

/** Queue a film, an episode or a whole season, one after the other. */
export async function downloadTitles(targets: DownloadTarget[], addons: InstalledAddon[], settings: AppSettings, toast: (message: string) => void) {
  const bridge = desktopBridge();
  if (!bridge || !premiumAllows("download")) return;
  if (preparing) { toast("Still preparing the last download. Try again in a moment."); return; }
  preparing = true;
  try {
    const have = new Set((await bridge.list()).filter((entry) => entry.status !== "failed")
      .map((entry) => `${entry.mediaType}:${entry.tmdbId}:${entry.season ?? ""}:${entry.episode ?? ""}`));
    const wanted = targets.filter(({ item, season, episode }) =>
      !have.has(`${item.mediaType === "tv" ? "tv" : "movie"}:${item.tmdbId ?? item.id}:${season ?? ""}:${episode ?? ""}`));
    if (!wanted.length) { toast("Already in your downloads."); return; }
    const missed: string[] = [];
    let added = 0;
    for (const [index, target] of wanted.entries()) {
      const name = target.episode != null ? `S${target.season} E${target.episode}` : target.item.title;
      toast(wanted.length > 1 ? `Finding sources: ${name} (${index + 1} of ${wanted.length})` : `Finding a source for ${name}...`);
      try {
        const stream = await findSource(target, addons);
        const result = stream ? await downloadToDesktop(target, stream, addons, settings) : "unsupported";
        if (result === "added" || result === "exists") added += 1;
        else missed.push(name);
      } catch { missed.push(name); }
    }
    const failed = missed.length ? ` No source to download for ${missed.join(", ")}.` : "";
    toast(added ? `${added === 1 ? "Download" : `${added} downloads`} started. Press Ctrl+J to see ${added === 1 ? "it" : "them"}.${failed}` : failed.trim());
  } finally { preparing = false; }
}
