// Offline downloads: queue, resume and the index of saved titles. No Electron in here,
// so the tests can run it in plain Node against a local server.

const { EventEmitter } = require("node:events");
const { randomUUID } = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");

const MAX_ACTIVE = 2;
const STALL_MS = 60_000;
const RETRY_WAITS_MS = [2_000, 5_000, 15_000, 30_000];
const SPARE_BYTES = 500 * 1024 * 1024;
const MAX_SUBTITLE_CHARS = 4 * 1024 * 1024;
const MAX_ART_BYTES = 8 * 1024 * 1024;
const WATCHED_AT = 0.92;

/** A safe Windows file or folder name. */
function safeName(text, fallback = "Untitled") {
  const name = String(text ?? "").normalize("NFC")
    .replace(/[<>:"/\\|?*\u0000-\u001f]/g, " ").replace(/\s+/g, " ").trim().slice(0, 100).replace(/[. ]+$/, "");
  if (!name) return fallback;
  return /^(con|prn|aux|nul|com\d|lpt\d)(\.|$)/i.test(name) ? `_${name}` : name;
}

const two = number => String(number).padStart(2, "0");

/** Folder and file name (no extension), e.g. "Show/Season 01" and "Show - S01E02 - Title". */
function locationFor(job) {
  const title = safeName(job.title);
  if (job.mediaType !== "tv") {
    const name = safeName(job.year ? `${title} (${job.year})` : title);
    return { folder: name, name };
  }
  const code = `S${two(job.season)}E${two(job.episode)}`;
  const suffix = job.episodeTitle ? ` - ${safeName(job.episodeTitle, "")}` : "";
  return { folder: path.join(title, `Season ${two(job.season)}`), name: safeName(`${title.slice(0, 50)} - ${code}${suffix}`) };
}

const keyOf = job => [job.mediaType, job.tmdbId, job.season ?? "", job.episode ?? ""].join(":");

/** What the first bytes say the file is. Links often answer with an error page or a playlist. */
function sniff(bytes) {
  if (bytes.length >= 4 && bytes.readUInt32BE(0) === 0x1a45dfa3) return { ext: "mkv" };
  if (bytes.length >= 8 && bytes.toString("latin1", 4, 8) === "ftyp") return { ext: "mp4" };
  const text = bytes.toString("latin1", 0, 256).trimStart();
  if (text.startsWith("#EXTM3U") || /^<(\?xml[^>]*>\s*<)?MPD/i.test(text)) return { error: "This source is a live stream playlist, not a file. Choose another source." };
  if (/^[<{[]/.test(text)) return { error: "The source sent an error page instead of a video. Choose another source." };
  return { ext: null };
}

class LinkError extends Error {} // this link is no good, try the next one
class FatalError extends Error {} // no point in retrying

const text = (value, max = 500) => typeof value === "string" ? value.slice(0, max) : "";
const webUrl = value => { try { return /^https?:$/.test(new URL(value).protocol) ? String(value) : null; } catch { return null; } };
const whole = value => Number.isInteger(value) && value >= 0 ? value : null;

/** Keep only known, well-formed fields of what the page sent. */
function cleanJob(raw) {
  if (!raw || typeof raw !== "object") return null;
  const mediaType = raw.mediaType === "tv" ? "tv" : "movie";
  const tmdbId = text(String(raw.tmdbId ?? ""), 80);
  const urls = (Array.isArray(raw.urls) ? raw.urls : []).map(webUrl).filter(Boolean).slice(0, 4);
  const season = whole(raw.season), episode = whole(raw.episode);
  if (!tmdbId || !text(raw.title) || !urls.length || (mediaType === "tv" && (season === null || episode === null))) return null;
  const headers = {};
  for (const [name, value] of Object.entries(raw.headers ?? {}).slice(0, 20)) {
    if (/^[\w-]{1,60}$/.test(name) && typeof value === "string" && !/[\r\n]/.test(value) && !/^(host|range|content-length|connection)$/i.test(name)) headers[name] = value;
  }
  return {
    mediaType, tmdbId, title: text(raw.title, 200), year: text(String(raw.year ?? ""), 10),
    season: mediaType === "tv" ? season : null, episode: mediaType === "tv" ? episode : null,
    episodeTitle: text(raw.episodeTitle, 200), overview: text(raw.overview, 2000),
    poster: webUrl(raw.poster), still: webUrl(raw.still),
    urls, headers, source: text(raw.source, 300), quality: text(raw.quality, 40),
    audioLanguage: text(raw.audioLanguage, 80), subtitleLanguage: text(raw.subtitleLanguage, 40),
    subtitles: (Array.isArray(raw.subtitles) ? raw.subtitles : []).slice(0, 12)
      .filter(sub => typeof sub?.text === "string" && sub.text.startsWith("WEBVTT") && sub.text.length <= MAX_SUBTITLE_CHARS)
      .map(sub => ({ lang: text(sub.lang, 40), label: text(sub.label, 120) || text(sub.lang, 40) || "Subtitles", text: sub.text }))
  };
}

class DownloadManager extends EventEmitter {
  /** @param options { indexFile, artFolder, root: () => string, fetch, waits?, stallMs?, freeBytes? } */
  constructor(options) {
    super();
    this.options = { waits: RETRY_WAITS_MS, stallMs: STALL_MS, freeBytes, ...options };
    this.running = new Map(); // id -> { controller, done }
    this.closed = false;
    this.entries = [];
    try {
      const saved = JSON.parse(fs.readFileSync(options.indexFile, "utf8"));
      if (Array.isArray(saved?.entries)) this.entries = saved.entries;
    } catch { /* first run */ }
    for (const entry of this.entries) {
      if (entry.status === "downloading") entry.status = "queued"; // the app was closed mid-download
      if (entry.status === "complete" && !fs.existsSync(entry.file)) { entry.status = "failed"; entry.error = "The file was moved or deleted."; }
    }
  }

  // ---------- Index ----------

  save() {
    clearTimeout(this.saveTimer);
    this.saveTimer = null;
    fs.mkdirSync(path.dirname(this.options.indexFile), { recursive: true });
    const draft = `${this.options.indexFile}.new`;
    fs.writeFileSync(draft, JSON.stringify({ version: 1, entries: this.entries }));
    fs.renameSync(draft, this.options.indexFile);
  }

  changed(now = false) {
    if (now) this.save();
    else this.saveTimer ??= setTimeout(() => this.save(), 2_000);
    this.emit("changed");
  }

  get(id) { return this.entries.find(entry => entry.id === id) ?? null; }

  /** For the pages: no source links, headers or disk paths. */
  list() {
    return this.entries.map(({ urls, headers, linkUsed, poster, still, file, part, etag, subtitles, posterFile, stillFile, ...entry }) => ({
      ...entry, hasPoster: Boolean(posterFile), hasStill: Boolean(stillFile),
      subtitles: subtitles.map(({ lang, label }) => ({ lang, label }))
    }));
  }

  // ---------- Commands ----------

  add(raw) {
    const job = cleanJob(raw);
    if (!job) return "invalid";
    const old = this.entries.find(entry => entry.key === keyOf(job));
    if (old && old.status !== "failed") return "exists";
    if (old) this.discard(old);

    const { folder, name } = locationFor(job);
    const directory = path.join(this.options.root(), folder);
    fs.mkdirSync(directory, { recursive: true });
    const base = path.join(directory, name);
    const used = new Set();
    const subtitles = job.subtitles.map(({ text: vtt, lang, label }) => {
      const code = safeName(lang, "und").toLowerCase();
      let file = `${base}.${code}.vtt`;
      for (let n = 2; used.has(file); n += 1) file = `${base}.${n}.${code}.vtt`;
      used.add(file);
      fs.writeFileSync(file, vtt);
      return { lang, label, file };
    });
    const entry = {
      ...job, subtitles, id: randomUUID(), key: keyOf(job), status: "queued", received: 0, total: 0, speed: 0,
      file: null, part: `${base}.part`, etag: null, error: null, position: 0, duration: 0, watched: false, addedAt: Date.now()
    };
    this.entries.push(entry);
    void this.saveArt(entry);
    this.changed(true);
    this.pump();
    return "added";
  }

  pause(id) {
    const entry = this.get(id);
    if (!entry || !["queued", "downloading"].includes(entry.status)) return;
    entry.status = "paused";
    this.running.get(id)?.controller.abort();
    this.changed(true);
    this.pump();
  }

  resume(id) {
    const entry = this.get(id);
    if (!entry || !["paused", "failed"].includes(entry.status)) return;
    entry.status = "queued";
    entry.error = null;
    this.changed(true);
    // A download paused a moment ago may still be closing its file.
    void (this.running.get(id)?.done ?? Promise.resolve()).then(() => this.pump());
  }

  async remove(id) {
    const entry = this.get(id);
    if (!entry) return;
    entry.status = "removed";
    const run = this.running.get(id);
    run?.controller.abort();
    await run?.done;
    this.discard(entry);
    this.changed(true);
    this.pump();
  }

  /** Forget an entry and delete the files this app wrote for it. */
  discard(entry) {
    this.entries = this.entries.filter(other => other !== entry);
    const files = [entry.file, entry.part, entry.posterFile, entry.stillFile, ...entry.subtitles.map(sub => sub.file)];
    for (const file of files) if (file) fs.rmSync(file, { force: true });
    // Folders go only once empty: rmdir refuses otherwise.
    let folder = path.dirname(entry.part);
    for (let level = 0; level < (entry.mediaType === "tv" ? 2 : 1); level += 1) {
      try { fs.rmdirSync(folder); } catch { break; }
      folder = path.dirname(folder);
    }
  }

  progress(id, position, duration) {
    const entry = this.get(id);
    if (!entry || !Number.isFinite(position) || !Number.isFinite(duration) || duration <= 0) return;
    entry.duration = duration;
    if (position / duration >= WATCHED_AT) { entry.watched = true; entry.position = 0; }
    else entry.position = Math.max(0, position);
    this.changed();
  }

  start() { this.pump(); }

  get active() { return this.running.size > 0; }

  /** Stop for app exit; unfinished downloads carry on at the next start. */
  async close() {
    this.closed = true;
    const runs = [...this.running.values()];
    for (const run of runs) run.controller.abort();
    await Promise.all(runs.map(run => run.done));
    for (const entry of this.entries) if (entry.status === "downloading") entry.status = "queued";
    this.save();
  }

  // ---------- Transfer ----------

  pump() {
    if (this.closed) return;
    for (const entry of this.entries) {
      if (this.running.size >= MAX_ACTIVE) return;
      if (entry.status !== "queued" || this.running.has(entry.id)) continue;
      const controller = new AbortController();
      const run = { controller, done: null };
      this.running.set(entry.id, run);
      entry.status = "downloading";
      run.done = this.download(entry, controller.signal).then(
        () => { entry.status = "complete"; entry.error = null; },
        error => {
          if (controller.signal.aborted) return; // paused, removed or closing: the status is already right
          entry.status = "failed";
          entry.error = error instanceof Error ? error.message : "Download failed";
        }
      ).then(() => {
        entry.speed = 0;
        this.running.delete(entry.id);
        if (entry.status !== "removed") this.changed(true);
        this.pump();
      });
      this.changed();
    }
  }

  async download(entry, signal) {
    let link = 0;
    let failures = 0;
    for (;;) {
      const before = entry.received;
      try {
        await this.transfer(entry, entry.urls[link], signal);
        return;
      } catch (error) {
        if (signal.aborted || error instanceof FatalError) throw error;
        if (["ENOSPC", "EACCES", "EPERM", "ENOENT"].includes(error?.code)) {
          throw new FatalError(error.code === "ENOSPC" ? "The disk is full." : "ARVIO can't write to the download folder.");
        }
        if (error instanceof LinkError) {
          if (++link < entry.urls.length) continue;
          throw error;
        }
        failures = entry.received > before ? 1 : failures + 1;
        if (failures > this.options.waits.length) throw new Error("The connection kept dropping. Resume to continue.");
        await sleep(this.options.waits[failures - 1], signal);
      }
    }
  }

  async transfer(entry, url, signal) {
    let offset = 0;
    try { offset = fs.statSync(entry.part).size; } catch { /* nothing yet */ }
    const stall = new AbortController();
    let timer = setTimeout(() => stall.abort(), this.options.stallMs);
    const alive = () => { clearTimeout(timer); timer = setTimeout(() => stall.abort(), this.options.stallMs); };
    const both = AbortSignal.any([signal, stall.signal]);
    let file = null;
    try {
      const response = await this.options.fetch(url, { headers: { ...entry.headers, ...(offset ? { Range: `bytes=${offset}-` } : {}) }, signal: both, credentials: "omit", cache: "no-store" });
      alive();
      if (response.status === 416 && offset) {
        // Already have it all, or the file changed: start over unless the size matches.
        await response.body?.cancel();
        if (entry.total && offset === entry.total) return this.finish(entry);
        fs.rmSync(entry.part, { force: true });
        throw new Error("The file changed on the server");
      }
      if (response.status >= 400) {
        await response.body?.cancel();
        if (response.status === 429 || response.status >= 500) throw new Error(`The source is busy (HTTP ${response.status})`);
        throw new LinkError("The link has expired. Download this title again from ARVIO.");
      }
      if (!response.body) throw new Error("Empty response");

      const range = response.headers.get("content-range")?.match(/^bytes (\d+)-\d+\/(\d+|\*)/i);
      const length = Number(response.headers.get("content-length")) || 0;
      const etag = response.headers.get("etag");
      let total;
      if (response.status === 206 && range && Number(range[1]) === offset) {
        total = Number(range[2]) || (length ? offset + length : 0);
        // A second link may lead to a different file: never join two files.
        if (offset && ((entry.total && total && total !== entry.total) || (entry.etag && etag && etag !== entry.etag && entry.linkUsed === url))) {
          await response.body.cancel();
          fs.rmSync(entry.part, { force: true });
          throw new Error("The file changed on the server");
        }
      } else {
        offset = 0; // the server sent the whole file
        total = length;
      }
      if (total && this.options.freeBytes(path.dirname(entry.part)) < total - offset + SPARE_BYTES) {
        await response.body.cancel();
        throw new FatalError(`Not enough disk space: this needs ${((total - offset) / 1024 ** 3).toFixed(1)} GB.`);
      }
      Object.assign(entry, { total, etag, received: offset, linkUsed: url });

      fs.mkdirSync(path.dirname(entry.part), { recursive: true });
      file = await fs.promises.open(entry.part, offset ? "r+" : "w");
      let head = offset ? null : Buffer.alloc(0);
      let mark = { at: Date.now(), bytes: offset };
      for await (const chunk of response.body) {
        both.throwIfAborted();
        alive();
        const bytes = Buffer.from(chunk.buffer, chunk.byteOffset, chunk.byteLength);
        if (head) {
          head = Buffer.concat([head, bytes.subarray(0, 256)]);
          if (head.length >= 8) {
            const kind = sniff(head);
            if (kind.error) throw new LinkError(kind.error);
            entry.ext = kind.ext;
            head = null;
          }
        }
        await file.write(bytes, 0, bytes.length, entry.received);
        entry.received += bytes.length;
        const elapsed = Date.now() - mark.at;
        if (elapsed >= 1_000) {
          entry.speed = Math.round((entry.received - mark.bytes) / elapsed * 1_000);
          mark = { at: Date.now(), bytes: entry.received };
          this.changed();
        }
      }
      both.throwIfAborted();
      if (entry.total && entry.received < entry.total) throw new Error("The download ended early");
      if (entry.received < 1024) throw new LinkError("The source sent an empty file. Choose another source.");
      await file.close();
      file = null;
      this.finish(entry);
    } catch (error) {
      if (stall.signal.aborted && !signal.aborted) throw new Error("The source stopped sending data");
      throw error;
    } finally {
      clearTimeout(timer);
      await file?.close().catch(() => {});
    }
  }

  finish(entry) {
    const fromUrl = entry.urls.map(url => path.extname(new URL(url).pathname).slice(1).toLowerCase()).find(ext => /^(mkv|mp4|m4v|webm|avi|mov|ts)$/.test(ext));
    const file = entry.part.replace(/part$/, entry.ext ?? fromUrl ?? "mkv");
    fs.renameSync(entry.part, file);
    entry.file = file;
    entry.received = entry.total = fs.statSync(file).size;
  }

  // ---------- Artwork ----------

  async saveArt(entry) {
    for (const [from, to] of [["poster", "posterFile"], ["still", "stillFile"]]) {
      if (!entry[from]) continue;
      try {
        const response = await this.options.fetch(entry[from], { signal: AbortSignal.timeout(20_000), credentials: "omit" });
        if (!response.ok || !/^image\//.test(response.headers.get("content-type") ?? "")) continue;
        const bytes = Buffer.from(await response.arrayBuffer());
        if (bytes.length > MAX_ART_BYTES || !this.entries.includes(entry)) continue;
        const file = path.join(this.options.artFolder, `${entry.id}-${from}`);
        fs.mkdirSync(this.options.artFolder, { recursive: true });
        fs.writeFileSync(file, bytes);
        entry[to] = file;
        this.changed();
      } catch { /* the library shows a plain tile */ }
    }
  }
}

function freeBytes(folder) {
  try { const info = fs.statfsSync(folder); return info.bavail * info.bsize; } catch { return Infinity; }
}

function sleep(ms, signal) {
  return new Promise((resolve, reject) => {
    const stop = () => { clearTimeout(timer); reject(signal.reason); };
    const timer = setTimeout(() => { signal.removeEventListener("abort", stop); resolve(); }, ms);
    signal.addEventListener("abort", stop, { once: true });
  });
}

/** The part of a file a Range header asks for: { start, end, partial }, or null when it can't be met. */
function byteRange(header, size) {
  const match = /^bytes=(\d*)-(\d*)$/.exec(header ?? "");
  if (!match || (!match[1] && !match[2])) return { start: 0, end: size - 1, partial: false };
  const start = match[1] ? Number(match[1]) : Math.max(0, size - Number(match[2]));
  const end = match[1] && match[2] ? Math.min(Number(match[2]), size - 1) : size - 1;
  return start < size && start <= end ? { start, end, partial: true } : null;
}

module.exports = { DownloadManager, byteRange, cleanJob, locationFor, safeName, sniff };
