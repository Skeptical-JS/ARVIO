const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { load, storage } = require('./load.cjs');

const web = path.resolve(__dirname, '..');
const vendor = path.join(web, 'lib/server/accountSync/vendor');
const syncMerge = require(path.join(vendor, 'syncMerge.js'));
const watchlistSync = require(path.join(vendor, 'watchlistSync.js'));

function mergeModule() {
  return load('lib/server/accountSync/merge.ts', {
    './vendor/syncMerge': syncMerge, './vendor/watchlistSync': watchlistSync,
    '../../addonChanges': load('lib/addonChanges.ts')
  });
}

// One module for the store and the route, reading this server's environment.
function siteAuth(globals) { return load('lib/server/siteAuth.ts', {}, globals); }

function server(t, extraEnv = {}) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'arvio-account-sync-'));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  const env = { NEXT_PUBLIC_SELF_HOSTED: 'true', ARVIO_TRUSTED_NETWORK_SYNC: 'true', ACCOUNT_SYNC_DIR: directory, ...extraEnv };
  const globals = { process: { env } };
  const auth = siteAuth(globals);
  const store = load('lib/server/accountSync/store.ts', { '../siteAuth': auth, './merge': mergeModule(), './vendor/syncMerge': syncMerge }, globals);
  class NextResponse extends Response {
    static json(data, init) { return Response.json(data, init); }
  }
  const route = load('app/api/account/[action]/route.ts', {
    'next/server': { NextResponse }, '@/lib/server/accountSync/store': store, '@/lib/server/siteAuth': auth,
    '@/lib/server/accountSync/vendor/syncMerge': syncMerge
  }, globals);
  const call = async (action, { method = 'POST', token, body } = {}) => {
    const headers = token ? { authorization: `Bearer ${token}` } : {};
    const request = new Request(`http://arvio.test/api/account/${action}`, {
      method, headers, body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body)
    });
    const response = await route.POST(request, { params: Promise.resolve({ action }) });
    return { status: response.status, body: await response.json() };
  };
  return { call, directory, env };
}

test('the vendored merge rules match ARVIO Cloud', (t) => {
  const hosted = path.resolve(web, '../netlify-auth-site/netlify/functions');
  if (!fs.existsSync(hosted)) return t.skip('netlify-auth-site is not in this checkout');
  for (const [copy, original] of [['syncMerge.js', '_sync-merge.js'], ['watchlistSync.js', '_watchlist-sync.js']]) {
    const text = (file) => fs.readFileSync(file, 'utf8').replace(/\r\n/g, '\n');
    assert.equal(text(path.join(vendor, copy)), text(path.join(hosted, original)), `${copy} drifted from ${original}`);
  }
});

test('the account API does not exist unless the server opts in', async (t) => {
  for (const env of [{ ARVIO_TRUSTED_NETWORK_SYNC: 'false' }, { NEXT_PUBLIC_SELF_HOSTED: 'false' }]) {
    const { call, directory } = server(t, env);
    assert.equal((await call('auth-login', { body: {} })).status, 404);
    assert.deepEqual(fs.readdirSync(directory), [], 'nothing is written to disk');
  }
});

test('a device joins without a password and its session protects every sync call', async (t) => {
  const { call } = server(t);
  const login = await call('auth-login', { body: {} });
  assert.equal(login.status, 200);
  const { access_token: access, refresh_token: refresh, user } = login.body;
  const claims = JSON.parse(Buffer.from(access.split('.')[1], 'base64url').toString());
  assert.equal(claims.iss, 'arvio-selfhost');
  assert.equal(claims.sub, user.id);
  assert.equal(claims.email, user.email);

  assert.equal((await call('account-sync-pull', { method: 'GET' })).status, 401);
  assert.equal((await call('account-sync-pull', { method: 'GET', token: refresh })).status, 401, 'a refresh token is not an access token');
  const forged = `${access.split('.').slice(0, 2).join('.')}.${Buffer.from('x'.repeat(32)).toString('base64url')}`;
  assert.equal((await call('account-sync-pull', { method: 'GET', token: forged })).status, 401);
  assert.equal((await call('account-sync-push', { token: forged, body: { payload: { profiles: [] } } })).status, 401);

  const refreshed = await call('auth-refresh', { body: { refresh_token: refresh } });
  assert.equal(refreshed.status, 200);
  assert.equal(refreshed.body.user.id, user.id, 'every device shares the one account');
  assert.equal((await call('auth-refresh', { body: { refresh_token: access } })).status, 401);
  assert.equal((await call('auth-login', { body: {} })).body.user.id, user.id);
});

test('one device pushes, another pulls the same profiles, addons and progress', async (t) => {
  const { call, directory } = server(t);
  const phone = (await call('auth-login', { body: {} })).body.access_token;
  const tv = (await call('auth-login', { body: {} })).body.access_token;

  const empty = await call('account-sync-pull', { method: 'GET', token: tv });
  assert.deepEqual([empty.status, empty.body.payload], [200, null]);
  assert.equal((await call('account-sync-cursor', { method: 'GET', token: tv })).body.revision, null);
  assert.equal((await call('account-sync-progress', { token: tv, body: { profileId: 'p1', op: 'remove', match: { id: '1', mediaType: 'movie' }, updatedAtMs: 1 } })).status, 409,
    'progress waits for a document to merge into, so the client falls back to a full write');

  const payload = {
    profiles: [{ id: 'p1', name: 'Me', updatedAt: 1 }],
    addons: [{ id: 'torrentio', manifestUrl: 'https://addon.example/manifest.json' }],
    traktTokens: { p1: { accessToken: 'trakt-token', updatedAt: 5 } }
  };
  assert.deepEqual((await call('account-sync-push', { token: phone, body: { payload, baseUpdatedAtMs: Date.now() } })).body, { accepted: true });
  const revision = (await call('account-sync-cursor', { method: 'GET', token: tv })).body.revision;
  assert.match(revision, /^[a-f0-9]{24}$/);

  const pulled = (await call('account-sync-pull', { method: 'GET', token: tv })).body.payload;
  assert.deepEqual(pulled.profiles.map((profile) => profile.id), ['p1']);
  assert.deepEqual(pulled.addons.map((addon) => addon.id), ['torrentio']);
  assert.equal(pulled.traktTokens.p1.accessToken, 'trakt-token');

  const item = { id: '603', mediaType: 'movie', title: 'The Matrix', progress: 40, resumePositionSeconds: 2400, durationSeconds: 6000, updatedAtMs: Date.now() };
  const progress = await call('account-sync-progress', { body: { profileId: 'p1', op: 'upsert', item, accessToken: tv } });
  assert.deepEqual([progress.status, progress.body.accepted, progress.body.applied], [200, true, true], 'a keepalive send carries its token in the body');
  const rows = (await call('account-sync-pull', { method: 'GET', token: phone })).body.payload.localContinueWatchingByProfile.p1;
  assert.equal(rows[0].id, '603');
  assert.notEqual((await call('account-sync-cursor', { method: 'GET', token: phone })).body.revision, revision);
  assert.equal((await call('account-sync-progress', { body: { profileId: 'p1', op: 'upsert', item } })).status, 401);
  assert.equal((await call('account-sync-progress', { token: tv, body: { profileId: '', op: 'upsert', item } })).status, 400);

  const stored = fs.readdirSync(directory).sort();
  assert.deepEqual(stored.filter((name) => !name.endsWith('.tmp')), ['account.json', 'identity.json']);
  if (process.platform !== 'win32') assert.equal(fs.statSync(path.join(directory, 'identity.json')).mode & 0o077, 0, 'the signing secret is private');
});

test('a stale device keeps profiles and addons another device added meanwhile', async (t) => {
  const { call, directory } = server(t);
  const token = (await call('auth-login', { body: {} })).body.access_token;
  const readAt = Date.now() - 1000;
  const base = { profiles: [{ id: 'p1', name: 'Me', createdAt: readAt - 1000 }], addons: [{ id: 'a1' }, { id: 'a2' }] };
  await call('account-sync-push', { token, body: { payload: base } });
  await call('account-sync-push', { token, body: { payload: {
    ...base, profiles: [...base.profiles, { id: 'p2', name: 'Kids', createdAt: Date.now() }], addons: [...base.addons, { id: 'a3' }]
  } } });

  // Read before p2/a3 existed; deletes a2 explicitly.
  await call('account-sync-push', { token, body: { baseUpdatedAtMs: readAt, payload: {
    profiles: [{ id: 'p1', name: 'Me', createdAt: readAt - 1000 }], addons: [{ id: 'a1' }],
    addonChanges: { a2: { updatedAt: Date.now(), removed: true } }
  } } });
  const payload = (await call('account-sync-pull', { method: 'GET', token })).body.payload;
  assert.deepEqual(payload.profiles.map((profile) => profile.id).sort(), ['p1', 'p2']);
  assert.deepEqual(payload.addons.map((addon) => addon.id).sort(), ['a1', 'a3']);
  assert.deepEqual(fs.readdirSync(path.join(directory, 'backups')).length, 1, 'the previous document is kept as a daily backup');
});

test('addon lists shrink only through an explicit removal', () => {
  const { mergeIntoStored } = mergeModule();
  const stored = { addons: [{ id: 'a' }, { id: 'b' }], addonsByProfile: { p1: [{ id: 'a' }, { id: 'b' }] } };
  const kept = mergeIntoStored(stored, { addons: [], addonsByProfile: { p1: [] } }, Date.now());
  const ids = (list) => JSON.parse(JSON.stringify(list.map((addon) => addon.id)));
  assert.deepEqual(ids(kept.addons), ['a', 'b']);
  assert.deepEqual(ids(kept.addonsByProfile.p1), ['a', 'b']);
  const removed = mergeIntoStored({ ...stored, addonChanges: { b: { updatedAt: 1, removed: false } } },
    { addons: [{ id: 'a' }, { id: 'b' }], addonChanges: { b: { updatedAt: 2, removed: true } } }, Date.now());
  assert.deepEqual(ids(removed.addons), ['a']);
  assert.deepEqual(ids(removed.addonsByProfile.p1), ['a']);
});

test('a self-hosted browser keeps only a session its own server issued', () => {
  const env = { NEXT_PUBLIC_SELF_HOSTED: 'true' };
  const token = (claims) => `e30.${Buffer.from(JSON.stringify(claims)).toString('base64url')}.sig`;
  for (const [iss, kept] of [['arvio-selfhost', true], ['arvio-netlify', false], [undefined, false]]) {
    const disk = storage();
    disk.saveStored('arvio.web.supabase.session', { accessToken: token({ iss, sub: 'u' }), refreshToken: 'r', userId: 'u', email: 'e', expiresAt: 0 });
    const { AuthClient } = load('lib/auth.ts', { './config': load('lib/config.ts', {}, { process: { env } }), './storage': disk, './http': {} }, { process: { env } });
    assert.equal(Boolean(new AuthClient().session), kept, String(iss));
  }
});

test('account sync is advertised to browsers only when the server opts in', () => {
  const m = load('lib/selfhostRuntimeConfig.ts');
  assert.equal(m.serverSelfhostRuntimeConfig({}).accountSync, false);
  assert.equal(m.serverSelfhostRuntimeConfig({ ARVIO_TRUSTED_NETWORK_SYNC: '1' }).accountSync, false);
  assert.equal(m.serverSelfhostRuntimeConfig({ ARVIO_TRUSTED_NETWORK_SYNC: 'true' }).accountSync, true);
  assert.equal(m.normalizeSelfhostRuntimeConfig({ accountSync: 'true' }).accountSync, false);
});

test('self-hosted browsers use this server for account sync only when it is shared', () => {
  const env = { NEXT_PUBLIC_SELF_HOSTED: 'true', NEXT_PUBLIC_NETLIFY_BACKEND_URL: 'https://auth.example' };
  const configFor = (accountSync) => load('lib/config.ts', {}, {
    process: { env }, window: { location: { origin: 'http://media.tailnet.ts.net:3000' }, __ARVIO_SELFHOST_CONFIG__: { accountSync } }
  });
  const shared = configFor(true);
  assert.equal(shared.config.accountBackendUrl, 'http://media.tailnet.ts.net:3000/api/account');
  assert.equal(shared.hasAccountBackend(), true);
  assert.equal(shared.selfhostAccountSync(), true);
  assert.equal(shared.hasNetlifyBackendUrl(), false, 'the hosted backend stays off');
  const local = configFor(false);
  assert.equal(local.config.accountBackendUrl, '');
  assert.equal(local.hasAccountBackend(), false);
});
