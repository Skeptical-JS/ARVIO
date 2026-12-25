// Phone remote control, browser side (web/docs/REMOTE-CONTROL.md): device
// identity, command validation, the player-command bus, the transport mapping
// onto the player, Play on decisions and the status a tab reports.
const test = require('node:test');
const assert = require('node:assert/strict');
const { load } = require('./load.cjs');

const plain = (value) => JSON.parse(JSON.stringify(value));
const protocol = load('lib/remote/protocol.ts');
const commands = load('lib/remote/commands.ts');
const status = load('lib/remote/status.ts');
const intents = () => load('lib/playIntent.ts');

function memoryStorage(initial = {}) {
  const values = new Map(Object.entries(initial));
  return { getItem: (key) => values.has(key) ? values.get(key) : null, setItem: (key, value) => values.set(key, String(value)), removeItem: (key) => values.delete(key), values };
}
const device = (globals = {}) => load('lib/remote/device.ts', { './protocol': protocol }, globals);

/* ---------- identity ---------- */

test('device and tab ids match the protocol pattern and persist', () => {
  const remote = device();
  const local = memoryStorage();
  const id = remote.remoteDeviceId(local);
  assert.match(id, protocol.REMOTE_LIMITS.deviceIdPattern);
  assert.equal(local.values.get('arvio.web.remote.deviceId'), id);
  assert.equal(device().remoteDeviceId(local), id, 'a reload keeps the browser id');
  const replaced = device().remoteDeviceId(memoryStorage({ 'arvio.web.remote.deviceId': 'bad id!' }));
  assert.match(replaced, protocol.REMOTE_LIMITS.deviceIdPattern, 'an invalid stored id is replaced');
  const session = memoryStorage();
  const tab = remote.remoteTabId(session);
  assert.match(tab, protocol.REMOTE_LIMITS.deviceIdPattern);
  assert.equal(session.values.get('arvio.web.remote.tabId'), tab);
  for (let i = 0; i < 50; i += 1) assert.match(remote.newRemoteId(), /^[A-Za-z0-9]{22}$/);
  assert.equal(device().remoteDeviceId(null).length, 22, 'works without storage');
});

test('the default name says browser and OS; saved names are cleaned', () => {
  const { defaultRemoteName, remotePlatform, cleanRemoteName, remoteDeviceName, setRemoteDeviceName, savedRemoteDeviceName } = device();
  const cases = {
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36': 'Chrome on Windows',
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36 Edg/131.0': 'Edge on Windows',
    'Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15': 'Safari on Mac',
    'Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0': 'Firefox on Linux',
    'Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/131.0 Mobile/15E148 Safari/604.1': 'Chrome on iPhone',
    'Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36': 'Chrome on ChromeOS',
    'Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36 OPR/115.0': 'Opera on Windows',
    '': 'Browser'
  };
  for (const [ua, name] of Object.entries(cases)) assert.equal(defaultRemoteName(ua), name, ua);
  assert.equal(remotePlatform(Object.keys(cases)[0]), 'windows');
  assert.equal(remotePlatform(''), 'web');
  assert.equal(cleanRemoteName('  Living\u0007 room\n TV  '), 'Living room TV');
  assert.equal(cleanRemoteName('x'.repeat(80)).length, 60);
  const local = memoryStorage();
  assert.equal(remoteDeviceName(local, Object.keys(cases)[0]), 'Chrome on Windows');
  setRemoteDeviceName('  Lounge laptop ', local);
  assert.equal(savedRemoteDeviceName(local), 'Lounge laptop');
  assert.equal(remoteDeviceName(local, ''), 'Lounge laptop');
  setRemoteDeviceName('   ', local);
  assert.equal(local.values.has('arvio.web.remote.deviceName'), false, 'an empty name goes back to the default');
});

test('remote control is on by default and the switch persists', () => {
  const events = [];
  const window = { dispatchEvent: (event) => events.push(event.type) };
  const { remoteControlEnabled, setRemoteControlEnabled } = device({ window, Event: class { constructor(type) { this.type = type; } } });
  const local = memoryStorage();
  assert.equal(remoteControlEnabled(local), true);
  setRemoteControlEnabled(false, local);
  assert.equal(remoteControlEnabled(local), false);
  setRemoteControlEnabled(true, local);
  assert.equal(remoteControlEnabled(local), true);
  assert.deepEqual(events, ['arvio:remote-settings', 'arvio:remote-settings']);
});

/* ---------- commands ---------- */

test('commands are validated like the server does and cleaned of extra fields', () => {
  const v = (command) => plain(commands.validateRemoteCommand(command));
  assert.deepEqual(v({ type: 'play', extra: 1 }), { type: 'play' });
  assert.deepEqual(v({ type: 'seek', positionSeconds: 12.5 }), { type: 'seek', positionSeconds: 12.5 });
  assert.equal(v({ type: 'seek', positionSeconds: -1 }), null);
  assert.equal(v({ type: 'seekBy', deltaSeconds: 3601 }), null);
  assert.deepEqual(v({ type: 'seekBy', deltaSeconds: -30 }), { type: 'seekBy', deltaSeconds: -30 });
  assert.equal(v({ type: 'volume', level: 1.2 }), null);
  assert.equal(v({ type: 'mute', muted: 'yes' }), null);
  assert.deepEqual(v({ type: 'subtitle', trackId: null }), { type: 'subtitle', trackId: null });
  assert.equal(v({ type: 'audio', trackId: '' }), null);
  assert.equal(v({ type: 'fullscreen' }), null);
  assert.equal(v(null), null);
  assert.deepEqual(v({ type: 'playMedia', media: { tmdbId: 1399, mediaType: 'tv', season: 1, episode: 2, imdbId: 'tt0944947', posterUrl: 'javascript:alert(1)' }, startPositionSeconds: 90, profileId: 'p1' }),
    { type: 'playMedia', media: { tmdbId: 1399, mediaType: 'tv', imdbId: 'tt0944947', season: 1, episode: 2 }, startPositionSeconds: 90, profileId: 'p1' });
  assert.equal(v({ type: 'playMedia', media: { tmdbId: 1399, mediaType: 'tv', season: 1 } }), null, 'an episode needs both numbers');
  assert.equal(v({ type: 'playMedia', media: { tmdbId: 1, mediaType: 'movie', season: 1, episode: 1 } }), null, 'a film has no episode');
  assert.equal(v({ type: 'playMedia', media: { tmdbId: 0, mediaType: 'movie' } }), null);
  assert.equal(v({ type: 'playMedia', media: { tmdbId: 1, mediaType: 'movie' }, startPositionSeconds: -5 }), null);
});

test('envelopes without a commandId are dropped; bad commands are still acknowledged', () => {
  assert.equal(commands.parseCommandEnvelope('not json'), null);
  assert.equal(commands.parseCommandEnvelope(JSON.stringify({ command: { type: 'play' } })), null);
  assert.deepEqual(plain(commands.parseCommandEnvelope(JSON.stringify({ commandId: 'c1', command: { type: 'nope' } }))), { commandId: 'c1', envelope: null });
  const parsed = commands.parseCommandEnvelope(JSON.stringify({ commandId: 'c2', command: { type: 'pause' }, from: { name: 'Pixel 8' }, sentAt: 5 }));
  assert.deepEqual(plain(parsed.envelope), { commandId: 'c2', command: { type: 'pause' }, from: { name: 'Pixel 8' }, sentAt: 5 });
});

test('runRemoteCommand routes transport to the player and playMedia to the host', async () => {
  const sent = [];
  const handlers = (overrides = {}) => ({
    enabled: () => true,
    transport: (action) => { sent.push(action); return action.type === 'next' ? { ok: false, error: 'unsupported' } : { ok: true }; },
    playMedia: async () => ({ ok: true, mode: 'auto' }),
    ...overrides
  });
  const envelope = (command) => ({ commandId: 'c', command, sentAt: 0 });
  assert.deepEqual(plain(await commands.runRemoteCommand(envelope({ type: 'seekBy', deltaSeconds: 10 }), handlers())), { ok: true });
  assert.deepEqual(plain(sent), [{ type: 'seekBy', deltaSeconds: 10 }]);
  assert.deepEqual(plain(await commands.runRemoteCommand(envelope({ type: 'next' }), handlers())), { ok: false, error: 'unsupported' });
  assert.deepEqual(plain(await commands.runRemoteCommand(envelope({ type: 'playMedia', media: { tmdbId: 1, mediaType: 'movie' } }), handlers())), { ok: true, mode: 'auto' });
  assert.deepEqual(plain(await commands.runRemoteCommand(null, handlers())), { ok: false, error: 'invalid_command' });
  assert.deepEqual(plain(await commands.runRemoteCommand(envelope({ type: 'play' }), handlers({ enabled: () => false }))), { ok: false, error: 'disabled' });
  const failing = await commands.runRemoteCommand(envelope({ type: 'playMedia', media: { tmdbId: 1, mediaType: 'movie' } }), handlers({ playMedia: async () => { throw new Error('boom'); } }));
  assert.deepEqual(plain(failing), { ok: false, error: 'failed', message: 'boom' });
});

test('the player-command bus reports whether an open player took a transport command', () => {
  const window = new EventTarget();
  const bus = load('lib/playerCommands.ts', {}, { window, CustomEvent });
  assert.deepEqual(plain(bus.dispatchPlayerTransport({ type: 'pause' })), { ok: false, error: 'not_playing' }, 'no player open');
  const listener = (event) => {
    if (event.detail.command !== 'transport') return;
    event.preventDefault();
    event.detail.result = event.detail.action.type === 'audio' ? { ok: false, error: 'invalid_command', message: 'unknown_track' } : { ok: true };
  };
  window.addEventListener(bus.PLAYER_COMMAND_EVENT, listener);
  assert.deepEqual(plain(bus.dispatchPlayerTransport({ type: 'pause' })), { ok: true });
  assert.deepEqual(plain(bus.dispatchPlayerTransport({ type: 'audio', trackId: 'x' })), { ok: false, error: 'invalid_command', message: 'unknown_track' });
  window.removeEventListener(bus.PLAYER_COMMAND_EVENT, listener);

  assert.equal(bus.readPlayerSnapshot(), null);
  let notified = 0;
  const stop = bus.subscribePlayerSnapshot(() => { notified += 1; });
  const detach = bus.attachPlayerSnapshot(() => ({ state: 'playing' }));
  assert.equal(bus.readPlayerSnapshot().state, 'playing');
  detach();
  assert.equal(bus.readPlayerSnapshot(), null);
  stop();
  assert.equal(notified, 2, 'attach and detach both notify');
});

/* ---------- transport → player ---------- */

function bridge() {
  return load('components/player/overlay/useRemoteBridge.ts', {
    react: { useEffect() {}, useRef: (value) => ({ current: value }) },
    '@/lib/playerCommands': {},
    '@/lib/playerSubtitles': { subtitleLanguageLabel: (code) => ({ en: 'English', fr: 'French' })[code] ?? code },
    '@/lib/remote/status': status
  });
}

function playerInput(overrides = {}) {
  const calls = [];
  const video = { paused: true, ended: false, muted: true, volume: 1, currentTime: 50, duration: 600, readyState: 4, pause() { calls.push('pause'); this.paused = true; } };
  const embedded = [{ label: 'English', language: 'en' }];
  const input = {
    videoRef: { current: video },
    transportRef: { current: { selectAudioTrack: (id) => { calls.push(['selectAudioTrack', id]); return true; } } },
    stream: { source: 's', addonName: 'A', url: 'https://cdn/x.mkv', subtitles: [{ id: '1', url: 'https://subs/en.srt', lang: 'en', label: 'en' }, { id: '2', url: 'https://subs/fr.srt', lang: 'fr', label: 'Forced' }] },
    item: null, selectedEpisode: null, title: 'T', liveTv: false, canAdvance: true,
    booted: true, playing: false, buffering: false, error: false, errorDetail: '', ended: false, playBlocked: false, volume: 1, muted: false,
    activeSubtitle: -1, embeddedTracks: embedded, embeddedChoice: null,
    selectSubtitle: (index) => calls.push(['selectSubtitle', index]),
    selectEmbedded: (track) => calls.push(['selectEmbedded', embedded.indexOf(track)]),
    transportTracks: { audioTracks: [], qualities: [], selectedAudioTrackId: null, selectedQualityId: null },
    remuxTracks: [{ index: 1, label: 'English 5.1', codec: 'eac3', browserPlayable: true, passthrough: false }, { index: 2, label: 'TrueHD', codec: 'truehd', browserPlayable: false, passthrough: false }],
    remuxAudioIndex: 1,
    switchRemuxAudio: (index) => calls.push(['switchRemuxAudio', index]),
    togglePlay: () => calls.push('togglePlay'),
    seekBy: (delta) => calls.push(['seekBy', delta]),
    flashControls: () => calls.push('flash'),
    playNextNow: () => calls.push('next'),
    onClose: () => calls.push('close'),
    ...overrides
  };
  return { input, calls, video };
}

test('each transport command maps onto the player controls', () => {
  const { runTransport } = bridge();
  const { input, calls, video } = playerInput();
  const run = (action) => plain(runTransport(input, action));
  assert.deepEqual(run({ type: 'play' }), { ok: true });
  assert.deepEqual(run({ type: 'toggle' }), { ok: true });
  video.paused = false;
  assert.deepEqual(run({ type: 'play' }), { ok: true }, 'already playing: nothing to do');
  assert.deepEqual(run({ type: 'pause' }), { ok: true });
  assert.deepEqual(run({ type: 'seek', positionSeconds: 900 }), { ok: true });
  assert.equal(video.currentTime, 600, 'seek clamps to the duration');
  assert.deepEqual(run({ type: 'seekBy', deltaSeconds: -10 }), { ok: true });
  assert.deepEqual(run({ type: 'volume', level: 0.4 }), { ok: true });
  assert.equal(video.volume, 0.4);
  assert.equal(video.muted, false, 'raising the volume unmutes');
  assert.deepEqual(run({ type: 'mute', muted: true }), { ok: true });
  assert.equal(video.muted, true);
  const fr = status.externalSubtitleId('https://subs/fr.srt');
  assert.deepEqual(run({ type: 'subtitle', trackId: fr }), { ok: true });
  assert.deepEqual(run({ type: 'subtitle', trackId: 'e:0' }), { ok: true });
  assert.deepEqual(run({ type: 'subtitle', trackId: null }), { ok: true });
  assert.deepEqual(run({ type: 'subtitle', trackId: 'x:00000000' }), { ok: false, error: 'invalid_command', message: 'unknown_track' });
  assert.deepEqual(run({ type: 'audio', trackId: 'r:1' }), { ok: true });
  assert.deepEqual(run({ type: 'audio', trackId: 'r:2' }), { ok: false, error: 'invalid_command', message: 'unknown_track' }, 'lossless-only tracks cannot be chosen');
  assert.deepEqual(run({ type: 'next' }), { ok: true });
  assert.deepEqual(run({ type: 'close' }), { ok: true });
  assert.deepEqual(plain(calls), ['togglePlay', 'togglePlay', 'pause', 'flash', 'flash', ['seekBy', -10],
    ['selectSubtitle', 1], ['selectEmbedded', 0], ['selectSubtitle', -1], ['switchRemuxAudio', 1], 'next', 'close']);
});

test('transport commands respect Live TV, missing tracks and engine audio', () => {
  const { runTransport } = bridge();
  const live = playerInput({ liveTv: true, canAdvance: false });
  assert.deepEqual(plain(runTransport(live.input, { type: 'seekBy', deltaSeconds: 10 })), { ok: false, error: 'unsupported' });
  assert.deepEqual(plain(runTransport(live.input, { type: 'seek', positionSeconds: 10 })), { ok: false, error: 'unsupported' });
  assert.deepEqual(plain(runTransport(live.input, { type: 'next' })), { ok: false, error: 'unsupported' });
  assert.deepEqual(plain(runTransport(live.input, { type: 'pause' })), { ok: true });
  const hls = playerInput({ transportTracks: { audioTracks: [{ id: '0', label: 'English' }, { id: '1', label: 'French', language: 'fr' }], qualities: [], selectedAudioTrackId: '0', selectedQualityId: null } });
  assert.deepEqual(plain(runTransport(hls.input, { type: 'audio', trackId: 't:1' })), { ok: true });
  assert.deepEqual(plain(hls.calls), [['selectAudioTrack', '1']]);
  const gone = playerInput({ videoRef: { current: null } });
  assert.deepEqual(plain(runTransport(gone.input, { type: 'play' })), { ok: false, error: 'not_playing' });
});

/* ---------- Play on ---------- */

test('only streams a browser can fetch are played exactly', () => {
  const ok = (stream) => commands.isBrowserPlayableRemoteStream(stream);
  assert.equal(ok({ url: 'https://real-debrid.example/d/abc/file.mkv' }), true);
  assert.equal(ok({ url: 'http://192.168.1.20:8096/video.mp4' }), true, 'LAN servers are fine');
  assert.equal(ok({ url: 'magnet:?xt=urn:btih:abc' }), false);
  assert.equal(ok({ url: '', infoHash: 'abc' }), false, 'a bare info hash');
  assert.equal(ok({ url: 'https://cdn.example/x.m3u8', behaviorHints: { proxyHeaders: { request: { Referer: 'https://site' } } } }), false);
  assert.equal(ok({ url: 'https://cdn.example/x.m3u8', behaviorHints: { proxyHeaders: { request: {} } } }), true);
  for (const host of ['localhost', 'app.localhost', '127.0.0.1', '127.8.9.10', '10.0.2.2', '[::1]', '0.0.0.0'])
    assert.equal(ok({ url: `http://${host}:11470/stream` }), false, host);
  assert.equal(ok({ url: 'not a url' }), false);
  assert.equal(ok(null), false);
});

const profiles = [
  { id: 'adult', name: 'Adult' },
  { id: 'locked', name: 'Locked', isLocked: true, pin: 'hash' },
  { id: 'kid', name: 'Kid', isKidsProfile: true }
];
const movie = { type: 'playMedia', media: { tmdbId: 603, mediaType: 'movie', title: 'The Matrix' } };

test('playMedia never crosses profiles', () => {
  const plan = (command, activeProfile, inApp = true) => plain(commands.planPlayMedia({ command, profiles, activeProfile, inApp }));
  const different = { ok: false, error: 'different_profile' };
  assert.equal(plan({ ...movie, profileId: 'adult' }, profiles[0]).switchTo, null, 'already in use');
  assert.equal(plan({ ...movie, profileId: 'adult' }, profiles[0]).profile.id, 'adult');
  assert.deepEqual(plan({ ...movie, profileId: 'kid' }, profiles[0]), different);
  assert.deepEqual(plan({ ...movie, profileId: 'adult' }, profiles[2]), different, 'a kids tab is not switched to an adult profile');
  assert.deepEqual(plan({ ...movie, profileId: 'locked' }, profiles[0]), different);
  assert.equal(plan({ ...movie, profileId: 'locked' }, profiles[1]).ok, true, 'a locked profile already in use stays');
  assert.deepEqual(plan({ ...movie, profileId: 'gone' }, profiles[0]), different, 'an unknown profile');
  assert.deepEqual(plan(movie, profiles[0]), different, 'a phone that names no profile');
});

test('playMedia opens the phone profile only when the tab has none', () => {
  const plan = (command, activeProfile, inApp = false) => plain(commands.planPlayMedia({ command, profiles, activeProfile, inApp }));
  assert.equal(plan({ ...movie, profileId: 'adult' }, null).switchTo.id, 'adult');
  assert.equal(plan({ ...movie, profileId: 'adult' }, profiles[2]).switchTo.id, 'adult', 'back on the profile picker');
  assert.deepEqual(plan({ ...movie, profileId: 'locked' }, profiles[1]), { ok: false, error: 'profile_locked' }, 'on the profile picker it needs its PIN');
  assert.deepEqual(plan({ ...movie, profileId: 'gone' }, null), { ok: false, error: 'no_profile' });
  assert.deepEqual(plan(movie, null), { ok: false, error: 'no_profile' });
  assert.deepEqual(plan(movie, profiles[0]), { ok: false, error: 'no_profile' }, 'nobody picked a profile here yet');
});

test('playMedia plays the exact stream when it can, otherwise picks its own', () => {
  const plan = (command) => plain(commands.planPlayMedia({ command: { profileId: 'adult', ...command }, profiles, activeProfile: profiles[0], inApp: true }));
  const stream = { url: 'https://cdn.example/matrix.mkv', addonName: 'Torrentio', quality: '1080p', infoHash: 'abc', subtitles: [{ url: 'https://subs/en.srt', lang: 'en' }], behaviorHints: { filename: 'Matrix.mkv', notWebReady: true } };
  const exact = plan({ ...movie, stream, startPositionSeconds: 120 });
  assert.equal(exact.mode, 'exact');
  assert.deepEqual(exact.stream, { source: 'Matrix.mkv', addonName: 'Torrentio', quality: '1080p', url: 'https://cdn.example/matrix.mkv', infoHash: 'abc',
    behaviorHints: { notWebReady: true, filename: 'Matrix.mkv' }, subtitles: [{ id: 'https://subs/en.srt', url: 'https://subs/en.srt', lang: 'en', label: 'en' }] });
  assert.equal(exact.resumeSeconds, 120);
  assert.deepEqual(exact.item, { id: 603, tmdbId: 603, mediaType: 'movie', title: 'The Matrix', imdbId: null, resumePositionSeconds: 120 });
  const magnet = plan({ ...movie, stream: { url: 'magnet:?xt=urn:btih:abc' } });
  assert.equal(magnet.mode, 'auto');
  assert.equal(magnet.stream, null);
  assert.equal('resumeSeconds' in magnet, false, 'no resume point: the tab uses its own');
  assert.equal(plan({ ...movie, startPositionSeconds: 0 }).resumeSeconds, 0, 'start over is kept');
  const episode = plan({ type: 'playMedia', media: { tmdbId: 1399, mediaType: 'tv', season: 2, episode: 3, episodeTitle: 'Ep' }, stream: { url: 'https://cdn/e.mkv' } });
  assert.equal(episode.mode, 'exact');
  assert.deepEqual(episode.item, { id: 1399, tmdbId: 1399, mediaType: 'tv', title: '', imdbId: null, seasonNumber: 2, episodeNumber: 3, episodeTitle: 'Ep' });
  const series = plan({ type: 'playMedia', media: { tmdbId: 1399, mediaType: 'tv' }, stream: { url: 'https://cdn/e.mkv' } });
  assert.equal(series.mode, 'auto', 'a series without an episode cannot use one file');
});

test('the Play on intent carries the episode, resume point and stream to details', () => {
  const intent = intents();
  intent.requestRemotePlayOnOpen({ mediaType: 'tv', id: 1399, seasonNumber: 2, episodeNumber: 3 }, { resumeSeconds: 30, stream: null }, 1000);
  assert.deepEqual(plain(intent.peekPlayOnOpen({ mediaType: 'tv', id: 1399 }, 1000)), { season: 2, episode: 3, remote: { resumeSeconds: 30, stream: null } });
  intent.requestPlayOnOpen({ mediaType: 'movie', id: 5 }, 1000);
  assert.deepEqual(plain(intent.peekPlayOnOpen({ mediaType: 'movie', id: 5 }, 1000)), { season: null, episode: null }, 'billboard intents are unchanged');
});

/* ---------- status ---------- */

test('track ids are stable and resolve back to the player track', () => {
  const external = [{ url: 'https://subs/en.srt', lang: 'en', label: 'en' }, { url: 'https://subs/en.srt', lang: 'en', label: 'dup' }, { url: 'https://subs/fr.srt', lang: 'fr', label: 'SDH' }];
  const tracks = plain(status.subtitleTracksFor(external, [{ label: '', language: 'de' }], (code) => ({ en: 'English', fr: 'French', de: 'German' })[code] ?? code));
  assert.deepEqual(tracks, [
    { id: 'e:0', label: 'German · embedded', lang: 'de' },
    { id: status.externalSubtitleId('https://subs/en.srt'), label: 'English', lang: 'en' },
    { id: status.externalSubtitleId('https://subs/fr.srt'), label: 'French · SDH', lang: 'fr' }
  ]);
  assert.match(tracks[1].id, /^x:[0-9a-f]{8}$/);
  assert.equal(status.externalSubtitleId('https://subs/en.srt'), tracks[1].id, 'same URL, same id');
  assert.deepEqual(plain(status.resolveSubtitleId(tracks[2].id, external, 1)), { kind: 'external', index: 2 });
  assert.deepEqual(plain(status.resolveSubtitleId('e:0', external, 1)), { kind: 'embedded', index: 0 });
  assert.equal(status.resolveSubtitleId('e:1', external, 1), null);
  assert.equal(status.activeSubtitleIdFor({ activeIndex: 2, external, embeddedIndex: -1 }), tracks[2].id);
  assert.equal(status.activeSubtitleIdFor({ activeIndex: -1, external, embeddedIndex: 0 }), 'e:0');
  assert.equal(status.activeSubtitleIdFor({ activeIndex: -1, external, embeddedIndex: -1 }), null);
  const engine = { audioTracks: [{ id: '3', label: 'English', language: 'en' }], selectedAudioTrackId: '3' };
  assert.deepEqual(plain(status.audioTracksFor(engine, [])), [{ id: 't:3', label: 'English', lang: 'en' }]);
  assert.equal(status.activeAudioIdFor(engine, -1), 't:3');
  assert.equal(status.activeAudioIdFor({ audioTracks: [], selectedAudioTrackId: null }, 4), 'r:4');
});

test('the player state and status follow the protocol', () => {
  const state = (overrides) => status.playerStateFor({ error: false, ended: false, booted: true, playing: false, buffering: false, ...overrides });
  assert.equal(state({ booted: false }), 'loading');
  assert.equal(state({ playing: true }), 'playing');
  assert.equal(state({ playing: true, buffering: true }), 'buffering');
  assert.equal(state({}), 'paused');
  assert.equal(state({ ended: true }), 'ended');
  assert.equal(state({ error: true, ended: true }), 'error');
  assert.equal(status.remoteStatusFor(null, 'Adult', 1), null);
  const snapshot = { state: 'playing', positionSeconds: 61.234, durationSeconds: 3600, volume: 0.5, muted: false, subtitleTracks: [], activeSubtitleId: null, audioTracks: [], activeAudioId: null, canNext: true, playBlocked: false, liveTv: false, streamLabel: '1080p · Torrentio',
    media: status.remoteMediaFor({ id: 1399, mediaType: 'tv', title: 'GoT', imdbId: 'bad', seasonNumber: 1, episodeNumber: 2, episodeTitle: 'The Kingsroad', image: 'https://image.tmdb.org/p.jpg', backdrop: '/relative.jpg' }, { season: 1, episode: 2 }, false), title: 'GoT' };
  const posted = plain(status.remoteStatusFor(snapshot, 'Adult', 99));
  assert.deepEqual(posted, { state: 'playing', media: { tmdbId: 1399, mediaType: 'tv', title: 'GoT', season: 1, episode: 2, episodeTitle: 'The Kingsroad', posterUrl: 'https://image.tmdb.org/p.jpg' },
    positionSeconds: 61.2, durationSeconds: 3600, volume: 0.5, muted: false, subtitleTracks: [], activeSubtitleId: null, audioTracks: [], activeAudioId: null, canNext: true, playBlocked: false,
    streamLabel: '1080p · Torrentio', profileName: 'Adult', updatedAt: 99 });
  assert.equal(status.statusSignature(posted), status.statusSignature({ ...posted, positionSeconds: 70, updatedAt: 120 }), 'the clock alone is not a change');
  assert.notEqual(status.statusSignature(posted), status.statusSignature({ ...posted, state: 'paused' }));
  assert.equal(status.remoteMediaFor({ id: 5, mediaType: 'tv', title: 'x', seasonNumber: 1 }, null, false).season, undefined, 'half an episode is left out');
  assert.equal(status.remoteMediaFor({ id: 5, mediaType: 'movie', title: 'x' }, null, true), null, 'Live TV has no TMDB identity');
});

/* ---------- receiver ---------- */

test('the receiver backs off 1 s to 30 s, and longer when the server refuses', () => {
  const receiver = load('lib/remote/receiver.ts', { './commands': commands, './status': status });
  assert.deepEqual([0, 1, 2, 3, 4, 5, 6, 20].map(receiver.reconnectDelay), [1000, 2000, 4000, 8000, 16000, 30000, 30000, 30000]);
  assert.equal(receiver.delayAfterRefusal(401, 4000), receiver.REFRESH_AND_RETRY);
  assert.equal(receiver.delayAfterRefusal(404, 4000), receiver.UNAVAILABLE_RETRY_MS);
  assert.equal(receiver.delayAfterRefusal(400, 4000), receiver.UNAVAILABLE_RETRY_MS);
  assert.equal(receiver.delayAfterRefusal(503, 4000), 60000);
  assert.equal(receiver.delayAfterRefusal(null, 4000), 4000);
  assert.equal(receiver.delayAfterRefusal(200, 8000), 8000);
});

test('the receiver acknowledges commands and posts status with a bearer token', async () => {
  const receiverModule = load('lib/remote/receiver.ts', { './commands': commands, './status': status }, { setInterval: () => 1, clearInterval() {} });
  const requests = [];
  const listeners = {};
  let source;
  const options = {
    identity: () => ({ deviceId: 'device-123', tabId: 'tab-12345', name: 'Lounge', platform: 'windows' }),
    token: async () => 'tok',
    refreshToken: async () => {},
    handlers: { enabled: () => true, transport: () => ({ ok: true }), playMedia: async () => ({ ok: true, mode: 'auto' }) },
    status: () => null,
    profileId: () => 'p1',
    active: () => true,
    createEventSource: (url) => { source = { url, closed: false, onerror: null, addEventListener: (type, fn) => { listeners[type] = fn; }, close() { this.closed = true; } }; return source; },
    fetch: async (url, init) => { requests.push({ url, init }); return { ok: true, status: 200 }; },
    now: () => 10_000
  };
  const receiver = new receiverModule.RemoteReceiver(options);
  receiver.start();
  await new Promise((resolve) => setImmediate(resolve));
  const url = new URL(source.url, 'http://server');
  assert.equal(url.pathname, '/api/remote/events');
  assert.deepEqual(Object.fromEntries(url.searchParams), { deviceId: 'device-123', tabId: 'tab-12345', name: 'Lounge', platform: 'windows', access_token: 'tok' });
  listeners.hello({ data: '{}' });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(requests[0].url, '/api/remote/status');
  assert.equal(requests[0].init.headers.Authorization, 'Bearer tok');
  assert.deepEqual(JSON.parse(requests[0].init.body), { deviceId: 'device-123', tabId: 'tab-12345', name: 'Lounge', platform: 'windows', active: true, profileId: 'p1', status: null });
  listeners.command({ data: JSON.stringify({ commandId: 'cmd-1', command: { type: 'pause' }, sentAt: 1 }) });
  await new Promise((resolve) => setTimeout(resolve, 10));
  const ack = requests.find((request) => request.url === '/api/remote/ack');
  assert.deepEqual(JSON.parse(ack.init.body), { commandId: 'cmd-1', ack: { ok: true } });
  assert.equal(ack.init.headers.Authorization, 'Bearer tok');
  receiver.stop();
  assert.equal(source.closed, true);
});
