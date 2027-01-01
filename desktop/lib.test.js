const test = require("node:test");
const assert = require("node:assert/strict");
const lib = require("./lib");

test("server addresses", () => {
  assert.equal(lib.parseServer("localhost:3000"), "http://localhost:3000");
  assert.equal(lib.parseServer(" my-pc.example.ts.net:8443/path "), "https://my-pc.example.ts.net:8443");
  assert.equal(lib.parseServer("http://192.168.1.5:3000/"), "http://192.168.1.5:3000");
  for (const bad of ["", "file:///c:/x", "javascript://x", "http://"]) assert.equal(lib.parseServer(bad), null);
});

test("only the server's own pages stay in the window", () => {
  const server = "http://localhost:3000";
  assert.equal(lib.staysInApp("http://localhost:3000/?view=tv", server), true);
  assert.equal(lib.staysInApp("http://localhost:3000.evil.example/", server), false);
  assert.equal(lib.staysInApp("http://localhost:3001/", server), false);
  assert.equal(lib.staysInApp("https://auth.arvio.tv/", server), false);
  assert.equal(lib.staysInApp("https://auth.arvio.tv/x", "https://web.arvio.tv"), true);
});

test("app links", () => {
  assert.equal(lib.isAllowedAppLink("vlc://https://x/y.mkv"), true);
  assert.equal(lib.isAllowedAppLink("ms-settings:display"), false);
  assert.equal(lib.isAllowedAppLink("file:///c:/windows/system32/calc.exe"), false);
});

test("user agent matches Chrome", () => {
  assert.equal(
    lib.chromeUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) ARVIO/1.0.0 Chrome/150.0.0.0 Electron/45.8.3 Safari/537.36"),
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36");
});

test("window position falls back when its monitor is gone", () => {
  const screens = [{ x: 0, y: 0, width: 1920, height: 1040 }];
  const ok = { x: 100, y: 50, width: 1280, height: 720 };
  assert.equal(lib.usableBounds(ok, screens), ok);
  assert.equal(lib.usableBounds({ ...ok, x: 2500 }, screens), null);
  assert.equal(lib.usableBounds(undefined, screens), null);
});
