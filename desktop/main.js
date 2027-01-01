const { app, BrowserWindow, dialog, ipcMain, Menu, Notification, powerSaveBlocker, protocol, Tray, nativeTheme, net, screen, session, shell } = require("electron");
const fs = require("node:fs");
const path = require("node:path");
const { DEFAULT_SERVER, parseServer, staysInApp, isWebUrl, isAllowedAppLink, chromeUserAgent, usableBounds, originOf } = require("./lib");
const { DownloadManager, byteRange } = require("./downloads");

const LIBRARY = "arvio-offline://app";
const OFFLINE_PAGE = path.join(__dirname, "offline.html");
const RETRY_MS = 3000;

let win = null;
let tray = null;
let quitting = false;
let retryTimer = null;
let downloads = null;

// ---------- Settings ----------

const configFile = () => path.join(app.getPath("userData"), "config.json");
let config = {};

function loadConfig() {
  try { config = JSON.parse(fs.readFileSync(configFile(), "utf8")) ?? {}; } catch { config = {}; }
  config.server = parseServer(config.server) ?? DEFAULT_SERVER;
}

function saveConfig(changes) {
  Object.assign(config, changes);
  try { fs.writeFileSync(configFile(), JSON.stringify(config, null, 2)); } catch (error) { console.error("Could not save settings", error); }
}

// ---------- Pages ----------

// Each page change takes a number, so a slow server check can't override a later choice.
let pageChange = 0;

async function serverAnswers() {
  try {
    const response = await net.fetch(`${config.server}/version.json`, { cache: "no-store", signal: AbortSignal.timeout(5000) });
    return response.status < 500;
  } catch {
    return false;
  }
}

async function loadServer() {
  clearTimeout(retryTimer);
  const change = ++pageChange;
  // Ask first: ARVIO's service worker would open its cached pages even with the server gone.
  const up = await serverAnswers();
  if (change !== pageChange || !win) return;
  if (!up) return showOffline("waiting");
  // A failed load is handled by did-fail-load.
  win.loadURL(config.server).catch(() => {});
}

function showOffline(mode) {
  clearTimeout(retryTimer);
  pageChange += 1;
  win.loadFile(OFFLINE_PAGE, { query: { server: config.server, mode } }).catch(() => {});
  if (mode === "waiting") retryTimer = setTimeout(retry, RETRY_MS);
}

async function retry() {
  const change = pageChange;
  const up = await serverAnswers();
  if (change !== pageChange || !win) return;
  if (up) loadServer();
  else retryTimer = setTimeout(retry, RETRY_MS);
}

const onOfflinePage = () => win.webContents.getURL().startsWith("file:");

/** Downloads work without the server, so they have their own page. */
function openLibrary() {
  clearTimeout(retryTimer);
  pageChange += 1;
  win.loadURL(`${LIBRARY}/library.html`).catch(() => {});
}

function connectTo(address) {
  const server = parseServer(address);
  if (!server) return showOffline("invalid");
  saveConfig({ server });
  loadServer();
}

// ---------- Window ----------

function showWindow() {
  if (!win) return;
  if (win.isMinimized()) win.restore();
  win.show();
  win.focus();
}

function rememberWindow() {
  saveConfig({ bounds: win.getNormalBounds(), maximized: win.isMaximized() });
}

function createWindow() {
  const bounds = usableBounds(config.bounds, screen.getAllDisplays().map(display => display.workArea));
  win = new BrowserWindow({
    width: 1360, height: 820, ...bounds,
    minWidth: 480, minHeight: 360,
    show: false,
    title: "ARVIO",
    icon: path.join(__dirname, "assets", "icon.png"),
    backgroundColor: "#000000",
    webPreferences: {
      preload: path.join(__dirname, "preload.js"),
      sandbox: true, contextIsolation: true, nodeIntegration: false,
      autoplayPolicy: "no-user-gesture-required"
    }
  });
  // Hidden, but its keyboard shortcuts still work.
  win.setMenuBarVisibility(false);

  if (!process.argv.includes("--hidden")) {
    win.once("ready-to-show", () => {
      if (config.maximized) win.maximize();
      win.show();
    });
  }

  // Like Discord: X keeps the app in the tray. Playback must not carry on unseen.
  win.on("close", event => {
    rememberWindow();
    if (quitting) return;
    event.preventDefault();
    win.webContents.executeJavaScript(
      "document.pictureInPictureElement || document.querySelectorAll('video, audio').forEach(media => media.pause()); 0"
    ).catch(() => {});
    win.hide();
  });
  win.on("query-session-end", () => { quitting = true; });
  win.on("closed", () => { win = null; });

  const contents = win.webContents;
  contents.on("did-fail-load", (_event, code, _text, _url, isMainFrame) => {
    const ABORTED = -3; // replaced by another navigation
    if (isMainFrame && code !== ABORTED && !onOfflinePage()) showOffline("waiting");
  });
  contents.on("render-process-gone", (_event, details) => {
    if (details.reason !== "clean-exit" && !quitting) loadServer();
  });

  contents.on("will-navigate", event => {
    if (onOfflinePage()) {
      event.preventDefault();
      if (originOf(event.url) === "https://connect.invalid" && new URL(event.url).pathname === "/downloads") openLibrary();
      else if (originOf(event.url) === "https://connect.invalid") connectTo(new URL(event.url).searchParams.get("server"));
      return;
    }
    if (event.url.startsWith("arvio-offline:")) return event.preventDefault();
    if (isWebUrl(event.url) && !staysInApp(event.url, config.server)) {
      event.preventDefault();
      shell.openExternal(event.url);
    }
  });
  contents.setWindowOpenHandler(({ url }) => {
    if (isWebUrl(url) || isAllowedAppLink(url)) shell.openExternal(url);
    return { action: "deny" };
  });

  loadServer();
}

// ---------- Permissions and downloads ----------

const APP_PERMISSIONS = new Set([
  "clipboard-read", "clipboard-sanitized-write", "fullscreen", "keyboardLock", "mediaKeySystem",
  "notifications", "pointerLock", "screen-wake-lock", "storage-access"
]);

function setUpSession() {
  const allowed = (permission, origin) =>
    permission === "fullscreen" || (origin === config.server && APP_PERMISSIONS.has(permission));

  session.defaultSession.setPermissionRequestHandler((_contents, permission, done, details) => {
    const origin = originOf(details.requestingUrl);
    if (permission === "openExternal") return done(origin === config.server && isAllowedAppLink(details.externalURL ?? ""));
    done(allowed(permission, origin));
  });
  session.defaultSession.setPermissionCheckHandler((_contents, permission, origin) => allowed(permission, originOf(origin)));

  // "Open in VLC" hands over a small playlist file. Open it instead of asking where to save it.
  session.defaultSession.on("will-download", (_event, item) => {
    if (!item.getURL().startsWith(`blob:${config.server}/`) || !/\.m3u$/i.test(item.getFilename())) return;
    const folder = path.join(app.getPath("temp"), "arvio-playlists");
    fs.mkdirSync(folder, { recursive: true });
    const file = path.join(folder, path.basename(item.getFilename()));
    item.setSavePath(file);
    item.once("done", (_done, state) => { if (state === "completed") shell.openPath(file); });
  });
}

// ---------- Downloads ----------

const downloadRoot = () => config.downloadFolder || path.join(app.getPath("videos"), "ARVIO");

function setUpDownloads() {
  const data = app.getPath("userData");
  downloads = new DownloadManager({
    indexFile: path.join(data, "downloads.json"), artFolder: path.join(data, "download-art"),
    root: downloadRoot, fetch: (url, options) => net.fetch(url, options)
  });

  let awake = null;
  let timer = null;
  let unfinished = new Set();
  const update = () => {
    timer = null;
    // Keep the computer from sleeping only while something is being saved.
    if (downloads.active && awake === null) awake = powerSaveBlocker.start("prevent-app-suspension");
    else if (!downloads.active && awake !== null) { powerSaveBlocker.stop(awake); awake = null; }
    const list = downloads.list();
    const busy = list.filter(entry => ["queued", "downloading"].includes(entry.status));
    const known = busy.filter(entry => entry.total);
    if (win && !win.isDestroyed()) {
      win.webContents.send("downloads:changed");
      win.setProgressBar(known.length ? known.reduce((sum, entry) => sum + entry.received, 0) / known.reduce((sum, entry) => sum + entry.total, 0) : -1);
    }
    if (!busy.length && unfinished.size) {
      const finished = list.filter(entry => unfinished.has(entry.id));
      const failed = finished.filter(entry => entry.status === "failed").length;
      const done = finished.filter(entry => entry.status === "complete").length;
      if (done || failed) {
        const note = new Notification({ title: failed ? "Some downloads failed" : "Downloads finished", body: [done && `${done} ready to watch offline`, failed && `${failed} failed`].filter(Boolean).join(", ") });
        note.on("click", () => { showWindow(); openLibrary(); });
        note.show();
      }
      unfinished = new Set();
    }
    for (const entry of busy) unfinished.add(entry.id);
  };
  downloads.on("changed", () => { timer ??= setTimeout(update, 400); });

  // Only the server's own page may add downloads; only the library page may manage them.
  const from = event => event.senderFrame && event.senderFrame === win?.webContents.mainFrame ? event.senderFrame.url : "";
  const fromServer = event => originOf(from(event)) === config.server;
  const fromLibrary = event => from(event).startsWith(`${LIBRARY}/`);
  ipcMain.handle("downloads:list", event => fromServer(event) || fromLibrary(event) ? downloads.list() : []);
  ipcMain.handle("downloads:add", (event, job) => fromServer(event) ? downloads.add(job) : "refused");
  ipcMain.handle("downloads:open", event => { if (fromServer(event)) openLibrary(); });
  ipcMain.handle("downloads:progress", (event, id, position, duration) => { if (fromLibrary(event)) downloads.progress(id, position, duration); });
  ipcMain.handle("downloads:command", async (event, name, id) => {
    if (!fromLibrary(event)) return;
    const file = downloads.get(id)?.file;
    if (name === "pause") downloads.pause(id);
    else if (name === "resume") downloads.resume(id);
    else if (name === "remove") await downloads.remove(id);
    else if (name === "open" && file) await shell.openPath(file);
    else if (name === "show" && file) shell.showItemInFolder(file);
    else if (name === "online") loadServer();
    else if (name === "folder") {
      const choice = await dialog.showOpenDialog(win, { title: "Save new downloads in", defaultPath: downloadRoot(), properties: ["openDirectory", "createDirectory"] });
      if (!choice.canceled) saveConfig({ downloadFolder: choice.filePaths[0] });
    }
  });

  protocol.handle("arvio-offline", request => serveLibrary(request).catch(() => new Response(null, { status: 404 })));
  downloads.start();
}

const PAGE_TYPES = { ".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8", ".png": "image/png" };
const PAGE_POLICY = "default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; worker-src 'self' blob:; style-src 'self' 'unsafe-inline'; img-src 'self'; media-src 'self' blob:; connect-src 'self' data: blob:";

async function serveLibrary(request) {
  const { host, pathname } = new URL(request.url);
  const [, kind, id, index] = pathname.split("/");
  const entry = host === "app" ? downloads.get(id) : null;
  if (kind === "media" && entry?.file) return serveFile(entry.file, "video/mp4", request.headers.get("range"));
  if (kind === "sub" && entry?.subtitles[index]) return serveFile(entry.subtitles[index].file, "text/vtt; charset=utf-8");
  if (kind === "art" && entry?.posterFile) return serveFile(entry.posterFile, "image/jpeg");
  const type = PAGE_TYPES[path.extname(pathname)];
  if (host !== "app" || !type || !/^\/[\w.-]+$/.test(pathname)) return new Response(null, { status: 404 });
  return new Response(await fs.promises.readFile(path.join(__dirname, "ui", pathname)), { headers: { "content-type": type, "content-security-policy": PAGE_POLICY } });
}

async function serveFile(file, type, rangeHeader) {
  const { size } = await fs.promises.stat(file);
  const range = byteRange(rangeHeader, size);
  if (!range) return new Response(null, { status: 416, headers: { "content-range": `bytes */${size}` } });
  const handle = await fs.promises.open(file);
  let position = range.start;
  const body = new ReadableStream({
    async pull(stream) {
      const bytes = Buffer.allocUnsafe(Math.min(256 * 1024, range.end + 1 - position));
      const { bytesRead } = bytes.length ? await handle.read(bytes, 0, bytes.length, position) : { bytesRead: 0 };
      if (!bytesRead) { await handle.close(); stream.close(); return; }
      position += bytesRead;
      stream.enqueue(new Uint8Array(bytes.buffer, bytes.byteOffset, bytesRead));
    },
    cancel: () => handle.close()
  });
  return new Response(body, { status: range.partial ? 206 : 200, headers: {
    "content-type": type, "accept-ranges": "bytes", "content-length": String(range.end - range.start + 1), "cache-control": "no-store",
    ...(range.partial ? { "content-range": `bytes ${range.start}-${range.end}/${size}` } : {})
  } });
}

// ---------- Menus ----------

function quit() {
  quitting = true;
  app.quit();
}

function setUpMenus() {
  Menu.setApplicationMenu(Menu.buildFromTemplate([
    { label: "ARVIO", submenu: [
      { label: "Reload", accelerator: "CmdOrCtrl+R", click: loadServer },
      { role: "togglefullscreen" },
      { role: "zoomIn" }, { role: "zoomIn", accelerator: "CmdOrCtrl+=", visible: false },
      { role: "zoomOut" }, { role: "resetZoom" },
      { role: "toggleDevTools" },
      { label: "Downloads", accelerator: "CmdOrCtrl+J", click: () => { openLibrary(); showWindow(); } },
      { label: "Close to tray", accelerator: "CmdOrCtrl+W", click: () => win?.close() },
      { label: "Quit", accelerator: "CmdOrCtrl+Q", click: quit }
    ] },
    { role: "editMenu" }
  ]));

  const startup = { args: ["--hidden"] };
  tray = new Tray(path.join(__dirname, "assets", "tray.ico"));
  tray.setToolTip("ARVIO");
  tray.on("click", showWindow);
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: "Open ARVIO", click: showWindow },
    { label: "Downloads", click: () => { openLibrary(); showWindow(); } },
    { type: "separator" },
    { label: "Start with Windows", type: "checkbox", enabled: app.isPackaged,
      checked: app.isPackaged && app.getLoginItemSettings(startup).openAtLogin,
      click: item => app.setLoginItemSettings({ ...startup, openAtLogin: item.checked }) },
    { label: "Server address…", click: () => { showOffline("change"); showWindow(); } },
    { type: "separator" },
    { label: "Quit ARVIO", click: quit }
  ]));
}

// ---------- Start ----------

protocol.registerSchemesAsPrivileged([{ scheme: "arvio-offline", privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true } }]);

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.setAppUserModelId("tv.arvio.desktop");
  app.userAgentFallback = chromeUserAgent(app.userAgentFallback);
  nativeTheme.themeSource = "dark";
  app.on("second-instance", showWindow);
  let saved = false;
  app.on("before-quit", event => {
    quitting = true;
    if (saved || !downloads) return;
    // Give running downloads a moment to close their files.
    event.preventDefault();
    Promise.race([downloads.close(), new Promise(resolve => setTimeout(resolve, 3_000))]).finally(() => { saved = true; app.quit(); });
  });
  app.on("window-all-closed", () => app.quit());
  app.whenReady().then(() => {
    loadConfig();
    setUpSession();
    setUpDownloads();
    createWindow();
    setUpMenus();
  });
}
