const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { load } = require('./load.cjs');

const web = path.resolve(__dirname, '..');
const vendor = path.join(web, 'lib/server/accountSync/vendor');
const syncMerge = require(path.join(vendor, 'syncMerge.js'));
const watchlistSync = require(path.join(vendor, 'watchlistSync.js'));

const DEVICE = 'browser-device-1';
const TAB_A = 'tab-aaaaaaaa';
const TAB_B = 'tab-bbbbbbbb';
const plain = (value) => JSON.parse(JSON.stringify(value));

function server(t, { env: extraEnv = {}, hub: hubOptions = {} } = {}) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'arvio-remote-'));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  const env = { NEXT_PUBLIC_SELF_HOSTED: 'true', ARVIO_TRUSTED_NETWORK_SYNC: 'true', ACCOUNT_SYNC_DIR: directory, ...extraEnv };
  const globals = { process: { env } };
  const merge = load('lib/server/accountSync/merge.ts', {
    './vendor/syncMerge': syncMerge, './vendor/watchlistSync': watchlistSync, '../../addonChanges': load('lib/addonChanges.ts')
  });
  const store = load('lib/server/accountSync/store.ts', { '../siteAuth': load('lib/server/siteAuth.ts', {}, globals), './merge': merge, './vendor/syncMerge': syncMerge }, globals);
  const protocol = load('lib/remote/protocol.ts');
  const validate = load('lib/server/remote/validate.ts', { '@/lib/remote/protocol': protocol });
  const hubModule = load('lib/server/remote/hub.ts', { '@/lib/remote/protocol': protocol }, globals);
  const sse = load('lib/server/remote/sse.ts', {}, globals);
  let clock = 1_000_000;
  let ids = 0;
  const intervals = [];
  const hub = new hubModule.RemoteHub({
    now: () => clock,
    newId: () => `cmd-${++ids}`,
    setInterval: (run, ms) => { const handle = { run, ms }; intervals.push(handle); return handle; },
    clearInterval: (handle) => intervals.splice(intervals.indexOf(handle), 1),
    ...hubOptions
  });
  class NextResponse extends Response {
    static json(data, init) { return Response.json(data, init); }
  }
  const route = load('app/api/remote/[action]/route.ts', {
    'next/server': { NextResponse },
    '@/lib/remote/protocol': protocol,
    '@/lib/server/accountSync/store': store,
    '@/lib/server/remote/hub': { ...hubModule, remoteHub: () => hub },
    '@/lib/server/remote/sse': sse,
    '@/lib/server/remote/validate': validate
  }, globals);

  const request = (action, { method, token, query = {}, body, signal, headers = {} } = {}) => {
    method ??= body === undefined ? 'GET' : 'POST';
    const url = new URL(`http://arvio.test/api/remote/${action}`);
    for (const [key, value] of Object.entries(query)) url.searchParams.set(key, value);
    const init = { method, signal, headers: { ...headers, ...(token ? { authorization: `Bearer ${token}` } : {}) } };
    if (body !== undefined) init.body = typeof body === 'string' ? body : JSON.stringify(body);
    const handler = method === 'GET' ? route.GET : route.POST;
    return handler(new Request(url, init), { params: Promise.resolve({ action }) });
  };
  const call = async (action, options) => {
    const response = await request(action, options);
    return { status: response.status, body: await response.json(), headers: response.headers };
  };
  const login = async () => (await store.accountStore(env).issueSession());
  const receiver = async (token, { deviceId = DEVICE, tabId = TAB_A, name = 'Firefox on Linux', platform = 'linux', signal } = {}) => {
    const response = await request('events', { query: { deviceId, tabId, name, platform, access_token: token }, signal });
    assert.equal(response.status, 200);
    return events(response);
  };
  const watcher = async (token, deviceId) => {
    const response = await request('watch', { query: { access_token: token, ...(deviceId ? { deviceId } : {}) } });
    assert.equal(response.status, 200);
    return events(response);
  };
  return {
    call, request, hub, intervals, env, login, receiver, watcher, validate,
    advance: (ms) => { clock += ms; }
  };
}

/** Reads a server-sent events body: next() resolves with the next event or comment. */
function events(response) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  let ended = false;
  let pending = null;
  const queue = [];
  const parse = () => {
    let index;
    while ((index = buffer.indexOf('\n\n')) >= 0) {
      const block = buffer.slice(0, index);
      buffer = buffer.slice(index + 2);
      if (block.startsWith(':')) { queue.push({ comment: block.slice(1).trim() }); continue; }
      const event = /^event: (.*)$/m.exec(block)?.[1];
      const data = /^data: (.*)$/m.exec(block)?.[1];
      queue.push({ event, data: data === undefined ? undefined : JSON.parse(data) });
    }
  };
  const next = async (timeoutMs = 1000) => {
    const deadline = Date.now() + timeoutMs;
    while (!queue.length) {
      if (ended) return null;
      // A read that outlives a timeout is kept for the next call, so no chunk is lost.
      pending ??= reader.read();
      let timer;
      const result = await Promise.race([
        pending,
        new Promise((resolve) => { timer = setTimeout(() => resolve('timeout'), Math.max(0, deadline - Date.now())); })
      ]);
      clearTimeout(timer);
      if (result === 'timeout') throw new Error('no event in time');
      pending = null;
      if (result.done) { ended = true; continue; }
      buffer += decoder.decode(result.value, { stream: true });
      parse();
    }
    return queue.shift();
  };
  /** Resolves with the next `event:` of that name, skipping pings and other events. */
  const nextEvent = async (name, timeoutMs) => {
    for (;;) {
      const item = await next(timeoutMs);
      if (!item) throw new Error(`stream ended before ${name}`);
      if (item.event === name) return item.data;
    }
  };
  return { response, next, nextEvent, cancel: () => reader.cancel(), get ended() { return ended; } };
}

test('the remote control routes do not exist unless the server shares its account', async (t) => {
  for (const env of [{ ARVIO_TRUSTED_NETWORK_SYNC: 'false' }, { NEXT_PUBLIC_SELF_HOSTED: 'false' }]) {
    const { call } = server(t, { env });
    for (const [action, method] of [['events', 'GET'], ['devices', 'GET'], ['command', 'POST'], ['watch', 'GET']]) {
      const response = await call(action, { method, body: method === 'POST' ? {} : undefined });
      assert.deepEqual([response.status, response.body], [404, { error: 'not_found' }], action);
    }
  }
});

test('every route needs a household access token', async (t) => {
  const { call, request, login } = server(t);
  const session = await login();
  for (const [action, method] of [['events', 'GET'], ['watch', 'GET'], ['devices', 'GET'], ['status', 'POST'], ['ack', 'POST'], ['command', 'POST']]) {
    for (const token of [undefined, 'not-a-token', session.refresh_token]) {
      const response = await call(action, { method, token, body: method === 'POST' ? {} : undefined, query: { deviceId: DEVICE, tabId: TAB_A } });
      assert.deepEqual([response.status, response.body], [401, { error: 'unauthorized' }], `${action} with ${token}`);
    }
  }
  const devices = await call('devices', { query: { access_token: session.access_token } });
  assert.equal(devices.status, 401, 'only the EventSource streams take the token in the query');
  assert.equal((await call('devices', { token: session.access_token })).status, 200);
  assert.equal((await call('unknown', { token: session.access_token })).status, 404);
  assert.equal((await call('command', { method: 'GET', token: session.access_token })).status, 405);
  const bad = await call('events', { query: { deviceId: 'short', tabId: TAB_A, access_token: session.access_token } });
  assert.deepEqual([bad.status, bad.body], [400, { error: 'invalid_device' }]);
  const response = await request('events', { query: { deviceId: DEVICE, tabId: TAB_A, access_token: session.access_token } });
  assert.equal(response.status, 200);
  await response.body.cancel();
});

test('a tab registers over its event stream and phones see it in the device list', async (t) => {
  const { call, login, receiver, advance } = server(t);
  const { access_token: token } = await login();
  const tab = await receiver(token, { name: '  Firefox\u0007 on\n Linux  ' });
  assert.equal(tab.response.headers.get('content-type'), 'text/event-stream; charset=utf-8');
  assert.equal(tab.response.headers.get('cache-control'), 'no-store, no-transform');
  assert.equal(tab.response.headers.get('x-accel-buffering'), 'no');
  assert.deepEqual(plain(await tab.next()), { event: 'hello', data: { protocol: 1, deviceId: DEVICE, tabId: TAB_A } });

  const listed = await call('devices', { token });
  assert.equal(listed.status, 200);
  assert.equal(listed.headers.get('cache-control'), 'no-store');
  assert.deepEqual(listed.body.devices, [{
    deviceId: DEVICE, name: 'Firefox on Linux', kind: 'web', platform: 'linux', online: true, lastSeenAt: 1_000_000, profileId: null, status: null
  }]);

  await tab.cancel();
  advance(60_000);
  const offline = (await call('devices', { token })).body.devices;
  assert.deepEqual(offline.map((device) => [device.deviceId, device.online, device.lastSeenAt]), [[DEVICE, false, 1_000_000]],
    'a closed tab stays listed as offline');
  assert.deepEqual((await call('command', { token, body: { deviceId: DEVICE, command: { type: 'pause' } } })).body, { error: 'device_offline' });
  advance(10 * 60_000);
  assert.deepEqual((await call('devices', { token })).body.devices, [], 'and is forgotten 10 minutes after it closed');
});

test('a command reaches the tab over its stream and the phone gets the tab\'s ack', async (t) => {
  const { call, login, receiver } = server(t);
  const { access_token: token } = await login();
  const tab = await receiver(token);
  await tab.nextEvent('hello');

  const playMedia = {
    type: 'playMedia', profileId: 'p1', startPositionSeconds: 120, ignored: true,
    media: { tmdbId: 1399, mediaType: 'tv', season: 1, episode: 2, title: 'Game of Thrones', imdbId: 'tt0944947' },
    stream: { url: 'https://cdn.example/e2.mkv', quality: '1080p', behaviorHints: { notWebReady: false, proxyHeaders: { request: { Referer: 'https://x.example' } } } }
  };
  const sending = call('command', { token, body: { deviceId: DEVICE, command: playMedia, from: { deviceId: 'phone-device-1', name: 'Pixel\u0000 8' } } });
  const envelope = await tab.nextEvent('command');
  assert.equal(envelope.commandId, 'cmd-1');
  assert.equal(envelope.sentAt, 1_000_000);
  assert.deepEqual(plain(envelope.from), { deviceId: 'phone-device-1', name: 'Pixel 8' });
  const { ignored, ...expected } = playMedia;
  assert.deepEqual(plain(envelope.command), expected, 'unknown fields are not relayed');

  const ack = await call('ack', { method: 'POST', token, body: { commandId: envelope.commandId, ack: { ok: true, mode: 'exact' } } });
  assert.deepEqual([ack.status, ack.body], [200, { ok: true }]);
  const sent = await sending;
  assert.deepEqual([sent.status, sent.body], [200, { delivered: true, commandId: 'cmd-1', ack: { ok: true, mode: 'exact' } }]);
  assert.deepEqual((await call('ack', { method: 'POST', token, body: { commandId: envelope.commandId, ack: { ok: true } } })).body, { ok: false },
    'an answered command cannot be acked twice');
  assert.deepEqual((await call('ack', { method: 'POST', token, body: { commandId: 'cmd-1', ack: { ok: 'yes' } } })).status, 400);
  await tab.cancel();
});

test('a command the tab does not answer in time still counts as delivered', async (t) => {
  const { call, login, receiver } = server(t, { hub: { ackTimeoutMs: 30 } });
  const { access_token: token } = await login();
  const tab = await receiver(token);
  const sent = await call('command', { token, body: { deviceId: DEVICE, command: { type: 'seekBy', deltaSeconds: -10 } } });
  assert.deepEqual(sent.body, { delivered: true, commandId: 'cmd-1', ack: null });
  assert.deepEqual(plain((await tab.nextEvent('command')).command), { type: 'seekBy', deltaSeconds: -10 });
  assert.deepEqual((await call('ack', { method: 'POST', token, body: { commandId: 'cmd-1', ack: { ok: true } } })).body, { ok: false },
    'a late ack is ignored');
  await tab.cancel();
});

test('commands for unknown or disconnected devices are refused', async (t) => {
  const { call, login, receiver } = server(t);
  const { access_token: token } = await login();
  const unknown = await call('command', { token, body: { deviceId: 'nobody-here', command: { type: 'play' } } });
  assert.deepEqual([unknown.status, unknown.body], [404, { error: 'device_offline' }]);

  const controller = new AbortController();
  const tab = await receiver(token, { signal: controller.signal });
  await tab.nextEvent('hello');
  controller.abort();
  assert.equal(await tab.next(), null, 'an aborted request ends its stream');
  const gone = await call('command', { token, body: { deviceId: DEVICE, command: { type: 'play' } } });
  assert.deepEqual([gone.status, gone.body], [404, { error: 'device_offline' }]);
});

test('commands that do not match the protocol are rejected', async (t) => {
  const { call, login, receiver, validate } = server(t);
  const { access_token: token } = await login();
  const tab = await receiver(token);
  const invalid = [
    { type: 'explode' }, { type: 'seek' }, { type: 'seek', positionSeconds: -1 }, { type: 'seek', positionSeconds: '10' },
    { type: 'seekBy', deltaSeconds: 3601 }, { type: 'seekBy', deltaSeconds: Number.NaN }, { type: 'volume', level: 1.5 },
    { type: 'mute', muted: 'true' }, { type: 'subtitle' }, { type: 'subtitle', trackId: 5 }, { type: 'audio', trackId: null },
    { type: 'audio', trackId: 'x'.repeat(201) }, { type: 'playMedia' }, { type: 'playMedia', media: { tmdbId: 0, mediaType: 'movie' } },
    { type: 'playMedia', media: { tmdbId: 1.5, mediaType: 'movie' } }, { type: 'playMedia', media: { tmdbId: 1, mediaType: 'anime' } },
    { type: 'playMedia', media: { tmdbId: 1, mediaType: 'tv', season: 1 } },
    { type: 'playMedia', media: { tmdbId: 1, mediaType: 'movie', posterUrl: 'javascript:alert(1)' } },
    { type: 'playMedia', media: { tmdbId: 1, mediaType: 'movie' }, stream: { url: '' } },
    { type: 'playMedia', media: { tmdbId: 1, mediaType: 'movie' }, stream: { url: 'https://x', subtitles: [{ url: 'https://s' }] } },
    { type: 'playMedia', media: { tmdbId: 1, mediaType: 'movie' }, startPositionSeconds: Infinity },
    { type: 'playMedia', media: { tmdbId: 1, mediaType: 'movie' }, profileId: '' },
    null, 'play', ['play']
  ];
  for (const command of invalid) {
    const response = await call('command', { token, body: { deviceId: DEVICE, command } });
    assert.deepEqual([response.status, response.body], [400, { error: 'invalid_command' }], JSON.stringify(command));
  }
  assert.equal((await call('command', { token, body: { deviceId: 'bad id!', command: { type: 'play' } } })).status, 400);
  assert.equal((await call('command', { token, body: '{not json' })).status, 400);
  assert.equal((await call('command', { token, body: [] })).status, 400);
  assert.deepEqual(plain(validate.parseCommand({ type: 'subtitle', trackId: null })), { type: 'subtitle', trackId: null });
  assert.deepEqual(plain(validate.parseCommand({ type: 'play', positionSeconds: 5 })), { type: 'play' });
  assert.deepEqual(plain(validate.parseCommand({ type: 'playMedia', media: { tmdbId: 1, mediaType: 'tv' } })),
    { type: 'playMedia', media: { tmdbId: 1, mediaType: 'tv' } }, 'a show without an episode is allowed');
  assert.equal((await tab.nextEvent('hello')).deviceId, DEVICE);
  await assert.rejects(tab.nextEvent('command', 100), /no event in time/, 'nothing invalid reached the tab');
  await tab.cancel();
});

test('names are trimmed, stripped of control characters and cut to 60 characters', (t) => {
  const { validate } = server(t);
  assert.equal(validate.sanitizeName('  Living\u0000 room‮ TV\t '), 'Living room TV');
  assert.equal(validate.sanitizeName('\u0001\u0002 '), '');
  assert.equal(validate.sanitizeName(42), '');
  assert.equal(Array.from(validate.sanitizeName('🎬'.repeat(100))).length, 60, 'emoji are not split');
});

test('a reconnecting tab replaces its older stream', async (t) => {
  const { call, login, receiver } = server(t);
  const { access_token: token } = await login();
  const old = await receiver(token);
  await old.nextEvent('hello');
  const fresh = await receiver(token);
  await fresh.nextEvent('hello');
  assert.equal(await old.next(), null, 'the older stream is closed');
  const devices = (await call('devices', { token })).body.devices;
  assert.deepEqual(devices.map((device) => [device.deviceId, device.online]), [[DEVICE, true]], 'closing the replaced stream does not take the device offline');
  const sending = call('command', { token, body: { deviceId: DEVICE, command: { type: 'toggle' } } });
  const envelope = await fresh.nextEvent('command');
  await call('ack', { method: 'POST', token, body: { commandId: envelope.commandId, ack: { ok: false, error: 'not_playing' } } });
  assert.deepEqual((await sending).body.ack, { ok: false, error: 'not_playing' });
  await fresh.cancel();
});

test('commands go to the tab that was active most recently', async (t) => {
  const { call, login, receiver, advance } = server(t);
  const { access_token: token } = await login();
  const a = await receiver(token, { tabId: TAB_A });
  advance(1000);
  const b = await receiver(token, { tabId: TAB_B });
  await a.nextEvent('hello');
  await b.nextEvent('hello');

  const send = async (expected, other) => {
    const sending = call('command', { token, body: { deviceId: DEVICE, command: { type: 'pause' } } });
    const envelope = await expected.nextEvent('command');
    await call('ack', { method: 'POST', token, body: { commandId: envelope.commandId, ack: { ok: true } } });
    assert.equal((await sending).body.ack.ok, true);
    await assert.rejects(other.nextEvent('command', 100), /no event in time/, 'the other tab gets nothing');
  };
  await send(b, a);
  advance(1000);
  const status = { deviceId: DEVICE, tabId: TAB_A, active: true, status: { state: 'playing', updatedAt: 5, positionSeconds: 10 } };
  assert.deepEqual((await call('status', { method: 'POST', token, body: status })).body, { ok: true });
  await send(a, b);
  advance(1000);
  await call('status', { method: 'POST', token, body: { deviceId: DEVICE, tabId: TAB_B, active: false, status: null } });
  await send(a, b);
  assert.equal((await call('devices', { token })).body.devices[0].status.state, 'playing',
    'the device shows the status of the tab commands go to');
  await a.cancel();
  await b.cancel();
});

test('a TV app is listed as a TV and may say it cannot open itself', async (t) => {
  const { call, login, receiver } = server(t);
  const { access_token: token } = await login();
  const tv = await receiver(token, { name: 'Living room', platform: 'android-tv' });
  await tv.nextEvent('hello');
  const [device] = (await call('devices', { token })).body.devices;
  assert.deepEqual([device.kind, device.platform, device.name], ['tv', 'android-tv', 'Living room']);
  const sending = call('command', { token, body: { deviceId: DEVICE, command: { type: 'playMedia', media: { tmdbId: 603, mediaType: 'movie' } } } });
  const { commandId } = await tv.nextEvent('command');
  await call('ack', { method: 'POST', token, body: { commandId, ack: { ok: false, error: 'cannot_open' } } });
  assert.deepEqual((await sending).body.ack, { ok: false, error: 'cannot_open' });
  await tv.cancel();
});

test('the device list names the profile of the tab commands go to', async (t) => {
  const { call, login, receiver, watcher } = server(t);
  const { access_token: token } = await login();
  const a = await receiver(token, { tabId: TAB_A });
  const phone = await watcher(token);
  const profile = async () => (await phone.nextEvent('devices')).devices[0].profileId;
  const post = (tabId, rest) => call('status', { method: 'POST', token, body: { deviceId: DEVICE, tabId, active: true, status: null, ...rest } });
  assert.equal(await profile(), null, 'nothing posted yet');
  await post(TAB_A, { profileId: 'p1' });
  assert.equal(await profile(), 'p1');
  await post(TAB_A, { profileId: 'p2' });
  assert.equal(await profile(), 'p2', 'switching profile updates the list though the player did not change');
  const b = await receiver(token, { tabId: TAB_B });
  await phone.nextEvent('devices');
  await post(TAB_B, { profileId: null });
  assert.equal(await profile(), null, 'the active tab is on the profile picker');
  await b.cancel();
  assert.equal(await profile(), 'p2', 'closing it leaves the other tab');
  await post(TAB_A, {});
  assert.equal(await profile(), null, 'a tab that does not say has no known profile');
  assert.equal((await post(TAB_A, { profileId: 7 })).status, 400);
  await a.cancel();
  await phone.cancel();
});

test('watching phones get the device list and every status', async (t) => {
  const { call, login, receiver, watcher, hub, intervals } = server(t);
  const { access_token: token } = await login();
  const all = await watcher(token);
  assert.deepEqual(plain(await all.nextEvent('devices')), { devices: [] });
  const other = await watcher(token, 'another-device');
  assert.deepEqual(plain(await other.nextEvent('devices')), { devices: [] });

  const tab = await receiver(token);
  await tab.nextEvent('hello');
  const listed = await all.nextEvent('devices');
  assert.deepEqual(listed.devices.map((device) => [device.deviceId, device.online]), [[DEVICE, true]]);

  const playing = { state: 'playing', updatedAt: 7, positionSeconds: 30, durationSeconds: 3600, volume: 0.5, muted: false,
    media: { tmdbId: 603, mediaType: 'movie', title: 'The Matrix' }, subtitleTracks: [{ id: 's1', label: 'English', lang: 'en' }],
    activeSubtitleId: null, canNext: false, extra: 'dropped' };
  await call('status', { method: 'POST', token, body: { deviceId: DEVICE, tabId: TAB_A, name: 'Laptop', active: true, status: playing } });
  const { extra, ...relayed } = playing;
  assert.deepEqual((await all.nextEvent('devices')).devices[0].name, 'Laptop', 'a rename updates the list');
  assert.deepEqual(plain(await all.nextEvent('status')), { deviceId: DEVICE, status: relayed });
  await call('status', { method: 'POST', token, body: { deviceId: DEVICE, tabId: TAB_A, status: null } });
  assert.deepEqual(plain(await all.nextEvent('status')), { deviceId: DEVICE, status: null });

  for (const body of [
    { deviceId: DEVICE, tabId: TAB_A },
    { deviceId: DEVICE, tabId: 'x', status: null },
    { deviceId: DEVICE, tabId: TAB_A, status: { state: 'dancing', updatedAt: 1 } },
    { deviceId: DEVICE, tabId: TAB_A, status: { state: 'playing', updatedAt: 1, volume: 2 } },
    { deviceId: DEVICE, tabId: TAB_A, status: { state: 'playing' } },
    { deviceId: DEVICE, tabId: TAB_A, active: 'yes', status: null }
  ]) assert.equal((await call('status', { method: 'POST', token, body })).status, 400, JSON.stringify(body));

  assert.equal(intervals.length, 1, 'one heartbeat for every stream');
  assert.equal(intervals[0].ms, 15_000);
  hub.tick();
  assert.deepEqual(plain(await all.next()), { comment: 'ping' });
  assert.deepEqual(plain(await tab.next()), { comment: 'ping' });
  await assert.rejects(other.nextEvent('status', 100), /no event in time/, 'a watch for another device hears nothing about this one');

  await tab.cancel();
  assert.deepEqual((await all.nextEvent('devices')).devices.map((device) => device.online), [false]);
  await all.cancel();
  await other.cancel();
  assert.equal(intervals.length, 0, 'the heartbeat stops with the last stream');
});

test('bodies over 64 KiB are refused', async (t) => {
  const { call, login, receiver } = server(t);
  const { access_token: token } = await login();
  const tab = await receiver(token);
  const huge = { deviceId: DEVICE, command: { type: 'audio', trackId: 'a' }, padding: 'x'.repeat(70 * 1024) };
  for (const action of ['command', 'status', 'ack']) {
    const response = await call(action, { method: 'POST', token, body: huge });
    assert.deepEqual([response.status, response.body], [413, { error: 'payload_too_large' }], action);
  }
  const declared = await call('status', { method: 'POST', token, body: '{}', headers: { 'content-length': String(1024 * 1024) } });
  assert.equal(declared.status, 413, 'a declared length past the limit is refused before reading');
  await tab.cancel();
});

test('the device list has a size limit and old offline devices make room', async (t) => {
  const { call, login, receiver, advance } = server(t, { hub: { maxDevices: 2 } });
  const { access_token: token } = await login();
  const first = await receiver(token, { deviceId: 'device-number-1' });
  await first.cancel();
  advance(1000);
  const second = await receiver(token, { deviceId: 'device-number-2' });
  const third = await receiver(token, { deviceId: 'device-number-3' });
  assert.deepEqual((await call('devices', { token })).body.devices.map((device) => device.deviceId).sort(), ['device-number-2', 'device-number-3']);
  const refused = await call('events', { query: { deviceId: 'device-number-4', tabId: TAB_A, access_token: token } });
  assert.deepEqual([refused.status, refused.body], [503, { error: 'too_many_devices' }]);
  await second.cancel();
  await third.cancel();
});
