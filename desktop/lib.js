// Pure helpers, kept apart from Electron so they can be tested with plain Node.

const DEFAULT_SERVER = "http://localhost:3000";

/** The origin for what someone typed as their server address, or null. */
function parseServer(input) {
  let text = String(input ?? "").trim();
  if (!text) return null;
  if (!/^[a-z][a-z0-9+.-]*:\/\//i.test(text)) {
    text = `${/^(localhost|127\.|\[::1\])/i.test(text) ? "http" : "https"}://${text}`;
  }
  try {
    const url = new URL(text);
    return url.protocol === "http:" || url.protocol === "https:" ? url.origin : null;
  } catch {
    return null;
  }
}

function originOf(url) {
  try { return new URL(url).origin; } catch { return null; }
}

/** Pages that open inside the window. Everything else goes to the default browser. */
function staysInApp(url, server) {
  const origin = originOf(url);
  // The hosted service signs in by redirecting through its own login site.
  return origin === server || (server === "https://web.arvio.tv" && origin === "https://auth.arvio.tv");
}

function isWebUrl(url) {
  return /^https?:\/\//i.test(url);
}

/** App links the page may hand to Windows, such as "Open in VLC". */
function isAllowedAppLink(url) {
  return /^(vlc|mailto):/i.test(url);
}

/** Look like plain Chrome: some sites refuse or downgrade unknown browsers. */
function chromeUserAgent(userAgent) {
  return userAgent.replace(/\s(?:Electron|ARVIO|arvio-desktop)\/\S+/gi, "");
}

/** Saved window position, unless it is on a monitor that is no longer there. */
function usableBounds(bounds, workAreas) {
  if (!bounds || ![bounds.x, bounds.y, bounds.width, bounds.height].every(Number.isFinite)) return null;
  const visible = workAreas.some(area =>
    bounds.x + bounds.width > area.x + 100 && bounds.x < area.x + area.width - 100
    && bounds.y >= area.y - 20 && bounds.y < area.y + area.height - 50);
  return visible ? bounds : null;
}

module.exports = { DEFAULT_SERVER, parseServer, staysInApp, isWebUrl, isAllowedAppLink, chromeUserAgent, usableBounds, originOf };
