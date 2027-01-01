const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const http = require("node:http");
const os = require("node:os");
const path = require("node:path");
const { DownloadManager, byteRange, cleanJob, locationFor, safeName } = require("./downloads");

const MKV = Buffer.concat([Buffer.from([0x1a, 0x45, 0xdf, 0xa3]), Buffer.alloc(400_000, 7)]);
MKV.writeUInt32BE(0xdeadbeef, 300_000);

async function setup(t, handler, options = {}) {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), "arvio-dl-"));
  const requests = [];
  const server = http.createServer((req, res) => { requests.push({ url: req.url, range: req.headers.range, referer: req.headers.referer }); handler(req, res, requests.length); });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const make = () => new DownloadManager({ indexFile: path.join(folder, "index.json"), artFolder: path.join(folder, "art"), root: () => path.join(folder, "media"), fetch, waits: [5, 5, 5], ...options });
  const manager = make();
  t.after(async () => { await manager.close(); server.closeAllConnections(); server.close(); fs.rmSync(folder, { recursive: true, force: true }); });
  return { manager, make, requests, folder, base: `http://127.0.0.1:${server.address().port}` };
}
const job = (base, extra = {}) => ({ mediaType: "tv", tmdbId: "1", title: "A: Show?", season: 1, episode: 2, episodeTitle: "Two", urls: [`${base}/a`], ...extra });
function send(req, res, body = MKV) {
  const range = byteRange(req.headers.range, body.length);
  if (!range) { res.writeHead(416); return res.end(); }
  res.writeHead(range.partial ? 206 : 200, { "content-length": range.end - range.start + 1, ...(range.partial ? { "content-range": `bytes ${range.start}-${range.end}/${body.length}` } : {}) });
  res.end(body.subarray(range.start, range.end + 1));
}
async function until(check) {
  for (let i = 0; i < 500; i += 1) { if (check()) return; await new Promise(resolve => setTimeout(resolve, 10)); }
  assert.fail("timed out");
}
const settled = manager => until(() => manager.entries.every(entry => !["queued", "downloading"].includes(entry.status)));

test("saves the video and its subtitles side by side", async t => {
  const { manager, base, folder, requests } = await setup(t, (req, res) => send(req, res));
  assert.equal(manager.add(job(base, { headers: { Referer: "https://x.example/", Host: "evil" }, subtitles: [
    { lang: "en", label: "English", text: "WEBVTT\n\nA" }, { lang: "en", label: "English SDH", text: "WEBVTT\n\nB" }, { lang: "fr", label: "bad", text: "<html>" }] })), "added");
  assert.equal(manager.add(job(base)), "exists");
  await settled(manager);
  const [entry] = manager.entries;
  assert.equal(entry.status, "complete", entry.error);
  assert.deepEqual(fs.readdirSync(path.join(folder, "media", "A Show", "Season 01")).sort(), [
    "A Show - S01E02 - Two.2.en.vtt", "A Show - S01E02 - Two.en.vtt", "A Show - S01E02 - Two.mkv"]);
  assert.deepEqual(fs.readFileSync(entry.file), MKV);
  assert.equal(requests[0].referer, "https://x.example/");
  const shown = JSON.stringify(manager.list());
  assert.ok(!shown.includes(base) && !shown.includes("Season 01"), "pages never see links or paths");
  await manager.remove(entry.id);
  assert.deepEqual(fs.readdirSync(path.join(folder, "media")), []);
});

test("continues after the connection drops", async t => {
  const { manager, base, requests } = await setup(t, (req, res, count) => {
    if (count > 1) return send(req, res);
    res.writeHead(200, { "content-length": MKV.length });
    res.write(MKV.subarray(0, 150_000), () => setTimeout(() => res.destroy(), 50));
  });
  manager.add(job(base));
  await settled(manager);
  assert.equal(manager.entries[0].status, "complete", manager.entries[0].error);
  assert.match(requests[1].range, /^bytes=[1-9]\d*-$/);
  assert.deepEqual(fs.readFileSync(manager.entries[0].file), MKV);
});

test("pause keeps the data, and a restart picks it up", async t => {
  let slow = true;
  const { manager, make, base, requests } = await setup(t, (req, res) => {
    if (!slow) return send(req, res);
    res.writeHead(200, { "content-length": MKV.length });
    res.write(MKV.subarray(0, 100_000));
  });
  manager.add(job(base));
  await until(() => manager.entries[0].received >= 100_000);
  manager.pause(manager.entries[0].id);
  await until(() => !manager.active);
  assert.equal(manager.entries[0].status, "paused");
  manager.resume(manager.entries[0].id);
  await until(() => requests.length === 2);
  await manager.close();
  slow = false;
  const next = make();
  assert.equal(next.entries[0].status, "queued");
  next.start();
  await settled(next);
  assert.equal(next.entries[0].status, "complete", next.entries[0].error);
  assert.deepEqual(fs.readFileSync(next.entries[0].file), MKV);
  await next.close();
});

test("an expired link falls back to the original one", async t => {
  const { manager, base } = await setup(t, (req, res) => {
    if (req.url === "/old") { res.writeHead(403); return res.end(); }
    if (req.url === "/original") { res.writeHead(302, { location: "/a" }); return res.end(); }
    send(req, res);
  });
  manager.add(job(base, { urls: [`${base}/old`, `${base}/original`] }));
  await settled(manager);
  assert.equal(manager.entries[0].status, "complete", manager.entries[0].error);
});

test("error pages, playlists and dead links fail with a reason", async t => {
  const { manager, base } = await setup(t, (req, res) => {
    if (req.url === "/gone") { res.writeHead(404); return res.end(); }
    res.end((req.url === "/html" ? "<!DOCTYPE html>" : "#EXTM3U\n").padEnd(2000, " "));
  });
  ["html", "m3u8", "gone"].forEach((name, index) => manager.add(job(base, { episode: index, urls: [`${base}/${name}`] })));
  await settled(manager);
  assert.deepEqual(manager.entries.map(entry => entry.status), ["failed", "failed", "failed"]);
  assert.match(manager.entries[0].error, /error page/);
  assert.match(manager.entries[1].error, /playlist/);
  assert.match(manager.entries[2].error, /expired/);
});

test("never joins two different files", async t => {
  const other = Buffer.concat([MKV, Buffer.alloc(10)]);
  const { manager, base } = await setup(t, (req, res, count) => {
    if (count > 1) return send(req, res, other);
    res.writeHead(200, { "content-length": MKV.length });
    res.write(MKV.subarray(0, 150_000), () => setTimeout(() => res.destroy(), 50));
  });
  manager.add(job(base));
  await settled(manager);
  assert.equal(manager.entries[0].status, "complete", manager.entries[0].error);
  assert.deepEqual(fs.readFileSync(manager.entries[0].file), other);
});

test("stops when the disk is too full or the source stalls", async t => {
  const full = await setup(t, (req, res) => send(req, res), { freeBytes: () => 1000 });
  full.manager.add(job(full.base));
  await settled(full.manager);
  assert.match(full.manager.entries[0].error, /disk space/);
  const stuck = await setup(t, (_req, res) => { res.writeHead(200, { "content-length": 9999 }); res.write("x"); }, { stallMs: 40 });
  stuck.manager.add(job(stuck.base));
  await settled(stuck.manager);
  assert.equal(stuck.manager.entries[0].status, "failed");
});

test("names, ranges, progress and bad input", async t => {
  assert.equal(safeName("..\\..\\x/y"), ".. .. x y");
  assert.equal(safeName("CON"), "_CON");
  assert.equal(safeName("..."), "Untitled");
  assert.equal(locationFor({ mediaType: "movie", title: "Film", year: "1999" }).name, "Film (1999)");
  assert.equal(cleanJob(job("file:///c:", { urls: ["file:///c:/x"] })), null);
  assert.equal(cleanJob({ ...job("http://x"), season: undefined }), null);
  assert.deepEqual(byteRange("bytes=-10", 100), { start: 90, end: 99, partial: true });
  assert.deepEqual(byteRange("bytes=5-500", 100), { start: 5, end: 99, partial: true });
  assert.equal(byteRange("bytes=100-", 100), null);
  const { manager, base } = await setup(t, (req, res) => send(req, res));
  manager.add(job(base));
  await settled(manager);
  const { id } = manager.entries[0];
  manager.progress(id, 50, 100);
  assert.equal(manager.entries[0].position, 50);
  manager.progress(id, 95, 100);
  assert.deepEqual([manager.entries[0].watched, manager.entries[0].position], [true, 0]);
});
