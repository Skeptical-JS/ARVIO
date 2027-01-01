// The offline library and player: a page inside the desktop app that needs no server.
import { probeAndPrepareRemux, type RemuxHandle } from "@/lib/remux";
import { attachExternalSubtitle, embeddedTextTracks } from "@/lib/playerSubtitles";

type Entry = {
  id: string; mediaType: "tv" | "movie"; tmdbId: string; title: string; year: string; season: number | null; episode: number | null;
  episodeTitle: string; quality: string; status: "queued" | "downloading" | "paused" | "failed" | "complete";
  received: number; total: number; speed: number; error: string | null; position: number; duration: number; watched: boolean;
  hasPoster: boolean; audioLanguage: string; subtitleLanguage: string; subtitles: Array<{ lang: string; label: string }>;
};
type Library = {
  list(): Promise<Entry[]>; onChange(listener: () => void): () => void;
  command(name: string, id?: string): Promise<void>; progress(id: string, position: number, duration: number): Promise<void>;
};
const library = (window as unknown as { arvioLibrary: Library }).arvioLibrary;
const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const video = $<HTMLVideoElement>("video"), subtitleMenu = $<HTMLSelectElement>("subtitles"), audioMenu = $<HTMLSelectElement>("audio");
let entries: Entry[] = [];

// ---------- List ----------

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className = "", text = ""): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text) node.textContent = text;
  return node;
}
const size = (bytes: number) => bytes >= 1024 ** 3 ? `${(bytes / 1024 ** 3).toFixed(1)} GB` : `${Math.round(bytes / 1024 ** 2)} MB`;
const clock = (seconds: number) => seconds >= 3600 ? `${Math.floor(seconds / 3600)} h ${Math.round(seconds % 3600 / 60)} min` : `${Math.max(1, Math.round(seconds / 60))} min`;
const nameOf = (entry: Entry) => entry.mediaType === "tv" ? `${entry.episode}. ${entry.episodeTitle || `Episode ${entry.episode}`}` : entry.title;

function describe(entry: Entry) {
  const done = entry.total ? `${size(entry.received)} of ${size(entry.total)}` : size(entry.received);
  if (entry.status === "queued") return "Waiting";
  if (entry.status === "paused") return `Paused · ${done}`;
  if (entry.status === "failed") return entry.error ?? "Failed";
  if (entry.status === "downloading") {
    const left = entry.speed && entry.total ? ` · ${clock((entry.total - entry.received) / entry.speed)} left` : "";
    return entry.received ? `${done}${entry.speed ? ` · ${(entry.speed / 1024 ** 2).toFixed(1)} MB/s` : ""}${left}` : "Starting…";
  }
  const languages = [...new Set(entry.subtitles.map(sub => sub.label))];
  return [entry.quality, size(entry.total), languages.length ? `Subtitles: ${languages.slice(0, 3).join(", ")}` : "",
    entry.watched ? "Watched" : entry.position > 30 ? `${clock(entry.duration - entry.position)} left` : ""].filter(Boolean).join(" · ");
}

function row(entry: Entry) {
  const node = el("div", "row");
  node.append(el("span", "name", nameOf(entry)));
  const buttons = el("div", "buttons");
  const button = (label: string, action: () => void, className = "") => {
    const item = el("button", className, label);
    item.dataset.key = `${entry.id}:${label}`;
    item.setAttribute("aria-label", `${label}: ${nameOf(entry)}`);
    item.onclick = action;
    buttons.append(item);
  };
  if (entry.status === "complete") {
    button(entry.position > 30 ? "Resume" : "Play", () => void play(entry), "play");
    button("Show file", () => void library.command("show", entry.id), "quiet");
  }
  if (entry.status === "queued" || entry.status === "downloading") button("Pause", () => void library.command("pause", entry.id));
  if (entry.status === "paused" || entry.status === "failed") button(entry.status === "failed" ? "Retry" : "Resume", () => void library.command("resume", entry.id));
  button("Delete", () => { if (confirm(`Delete the download of ${nameOf(entry)}?`)) void library.command("remove", entry.id); }, "quiet");
  node.append(buttons, el("span", `info ${entry.status === "failed" ? "error" : ""}`, describe(entry)));
  if (["downloading", "paused"].includes(entry.status) && entry.total) {
    const bar = el("progress");
    bar.max = entry.total; bar.value = entry.received;
    node.append(bar);
  }
  return node;
}

function render() {
  const focused = (document.activeElement as HTMLElement | null)?.dataset.key;
  const saved = entries.reduce((sum, entry) => sum + entry.received, 0);
  $("usage").textContent = saved ? `${size(saved)} on this computer` : "";
  const titles = new Map<string, Entry[]>();
  for (const entry of entries) {
    const key = `${entry.mediaType}:${entry.tmdbId}`;
    titles.set(key, [...(titles.get(key) ?? []), entry]);
  }
  const list = $("list");
  list.replaceChildren(...[...titles.values()].map(group => {
    const section = el("section", "title");
    const art = group.find(entry => entry.hasPoster);
    const poster = el("img", "poster");
    poster.alt = "";
    poster.src = art ? `/art/${art.id}` : "/icon.png";
    const body = el("div");
    body.append(el("h2", "", group[0].title));
    let season: number | null = null;
    for (const entry of inOrder(group)) {
      if (entry.season !== season) { season = entry.season; body.append(el("h3", "", season === 0 ? "Specials" : `Season ${season}`)); }
      body.append(row(entry));
    }
    section.append(poster, body);
    return section;
  }));
  if (!entries.length) list.append(el("p", "empty", "Nothing downloaded yet. Open a film or show in ARVIO and choose Download."));
  if (focused) list.querySelector<HTMLElement>(`[data-key="${CSS.escape(focused)}"]`)?.focus();
}
const inOrder = (group: Entry[]) => [...group].sort((a, b) => (a.season ?? 0) - (b.season ?? 0) || (a.episode ?? 0) - (b.episode ?? 0));

async function refresh() {
  entries = await library.list();
  if (!current) render();
}

// ---------- Player ----------

let current: Entry | null = null;
let remux: RemuxHandle | null = null;
let detachSubtitle: (() => void) | null = null;
let run = 0;
let lastSaved = 0;

const remembered = (key: string) => localStorage.getItem(key);
const nextOf = (entry: Entry) => entry.mediaType !== "tv" ? undefined
  : inOrder(entries.filter(other => other.mediaType === "tv" && other.tmdbId === entry.tmdbId && other.status === "complete"))
    .find(other => (other.season! - entry.season! || other.episode! - entry.episode!) > 0);

function savePosition() {
  // Before the saved position is applied, the clock still says 0.
  if (current && ready && video.duration) void library.progress(current.id, video.currentTime, video.duration);
}
let ready = false;

function unload() {
  savePosition();
  run += 1;
  ready = false;
  detachSubtitle?.(); detachSubtitle = null;
  remux?.destroy(); remux = null;
  video.removeAttribute("src");
  video.load();
  $("message").hidden = true;
}

function fail(reason: string) {
  $("message").querySelector("p")!.textContent = `This file can't play here. ${reason}`;
  $("message").hidden = false;
}

/** The menu lists saved subtitle files first, then the ones inside the video. */
function fillSubtitles() {
  if (!current) return;
  const chosen = subtitleMenu.value;
  const options = [new Option("Off", "off"), ...current.subtitles.map((sub, index) => new Option(sub.label, `file:${index}`)),
    ...embeddedTextTracks(video).map((track, index) => new Option(`${track.label || track.language || "Subtitles"} (in video)`, `track:${index}`))];
  subtitleMenu.replaceChildren(...options);
  if (options.some(option => option.value === chosen)) subtitleMenu.value = chosen;
}
function applySubtitle() {
  if (!current) return;
  detachSubtitle?.();
  const [kind, index] = subtitleMenu.value.split(":");
  const file = kind === "file" ? current.subtitles[Number(index)] : undefined;
  detachSubtitle = attachExternalSubtitle(video, file ? { url: `/sub/${current.id}/${index}`, lang: file.lang, label: file.label } : null,
    () => undefined, { showTrack: kind === "track" ? embeddedTextTracks(video)[Number(index)] : null });
}
function initialSubtitle(entry: Entry) {
  const wanted = remembered("subtitle") ?? (entry.subtitleLanguage ? null : "off");
  if (wanted === "off") return "off";
  const match = entry.subtitles.findIndex(sub => sub.lang === wanted);
  return entry.subtitles.length ? `file:${Math.max(0, match)}` : "off";
}

async function play(entry: Entry, audioIndex?: number, at?: number) {
  unload();
  const mine = run;
  const same = current?.id === entry.id;
  current = entry;
  const start = at ?? entry.position;
  $("player").hidden = false;
  $("playing").textContent = entry.mediaType === "tv" ? `${entry.title} · S${entry.season} E${entry.episode} · ${entry.episodeTitle}` : entry.title;
  $("next").hidden = !nextOf(entry);
  if (!same) { subtitleMenu.value = "off"; fillSubtitles(); subtitleMenu.value = initialSubtitle(entry); }
  video.focus();

  const url = new URL(`/media/${entry.id}`, location.href).href;
  let problem = "";
  const handle = await probeAndPrepareRemux(url, undefined, remembered("audio") ?? entry.audioLanguage, { onError: message => { problem = message; if (ready) fail(message); } });
  if (mine !== run) { handle?.destroy(); return; }
  const tracks = handle?.probe.audioTracks ?? [];
  const chosen = audioIndex ?? handle?.probe.chosenAudioIndex ?? -1;
  audioMenu.replaceChildren(...tracks.map(track => { const option = new Option(track.label, String(track.index)); option.disabled = !track.browserPlayable; return option; }));
  audioMenu.value = String(chosen);
  $("audioBox").hidden = tracks.length < 2;
  try {
    // A plain MP4 with ordinary audio plays as it is; everything else is repackaged on the fly.
    const plain = !handle || (/mp4|quicktime|webm/i.test(handle.probe.container) && chosen === (tracks[0]?.index ?? -1) && (tracks[chosen]?.passthrough ?? true));
    if (handle && !handle.probe.videoPlayable) throw new Error(handle.probe.videoReason);
    if (plain) {
      handle?.destroy();
      video.src = url;
      await new Promise<void>((resolve, reject) => {
        video.onloadedmetadata = () => resolve();
        video.onerror = () => reject(new Error(problem || video.error?.message || "Unknown format."));
      });
      if (mine !== run) return;
      if (start) video.currentTime = start;
    } else {
      remux = handle;
      await handle!.start(video, chosen, start);
    }
    if (mine !== run) return;
    ready = true;
    fillSubtitles();
    applySubtitle();
    await video.play();
  } catch (error) {
    if (mine === run) fail(error instanceof Error ? error.message : "");
  }
}

async function closePlayer() {
  if (document.fullscreenElement) await document.exitFullscreen();
  unload();
  current = null;
  $("player").hidden = true;
  await refresh();
}

video.addEventListener("timeupdate", () => { if (Date.now() - lastSaved > 5_000) { lastSaved = Date.now(); savePosition(); } });
video.addEventListener("pause", savePosition);
video.addEventListener("ended", () => { savePosition(); const next = current && nextOf(current); if (next) void play(next); else void closePlayer(); });
video.textTracks.addEventListener("addtrack", fillSubtitles);
window.addEventListener("pagehide", savePosition);
subtitleMenu.onchange = () => {
  const file = subtitleMenu.value.startsWith("file:") ? current?.subtitles[Number(subtitleMenu.value.slice(5))] : undefined;
  if (file) localStorage.setItem("subtitle", file.lang);
  else if (subtitleMenu.value === "off") localStorage.setItem("subtitle", "off");
  applySubtitle();
};
audioMenu.onchange = () => {
  const language = remux?.probe.audioTracks[Number(audioMenu.value)]?.language;
  if (language) localStorage.setItem("audio", language);
  if (current) void play(current, Number(audioMenu.value), video.currentTime);
};
$("back").onclick = () => void closePlayer();
$("next").onclick = () => { const next = current && nextOf(current); if (next) void play(next); };
$("external").onclick = () => { if (current) void library.command("open", current.id); };
$("online").onclick = () => void library.command("online");
$("folder").onclick = () => void library.command("folder");

window.addEventListener("keydown", event => {
  if (!current || event.ctrlKey || event.altKey || event.target instanceof HTMLSelectElement) return;
  const button = event.target instanceof HTMLButtonElement;
  const actions: Record<string, () => void> = {
    ArrowLeft: () => { video.currentTime = Math.max(0, video.currentTime - 10); },
    ArrowRight: () => { video.currentTime += 10; },
    ArrowUp: () => { video.volume = Math.min(1, video.volume + 0.05); },
    ArrowDown: () => { video.volume = Math.max(0, video.volume - 0.05); },
    f: () => { void (document.fullscreenElement ? document.exitFullscreen() : video.requestFullscreen()); },
    m: () => { video.muted = !video.muted; },
    Escape: () => { if (!document.fullscreenElement) void closePlayer(); },
    ...(button ? {} : { " ": () => { void (video.paused ? video.play() : video.pause()); } })
  };
  const action = actions[event.key.length === 1 ? event.key.toLowerCase() : event.key];
  if (!action) return;
  event.preventDefault();
  event.stopPropagation();
  action();
}, true);

library.onChange(() => void refresh());
void refresh();
