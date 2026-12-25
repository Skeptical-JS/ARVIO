const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { parseEnv } = require('node:util');
const { scryptSync } = require('node:crypto');
const { load } = require('./load.cjs');

const PASSWORD = 'correct horse battery';
// Cheap parameters: the format carries its own cost.
const hashOf = (password, salt = 'c2FsdHNhbHRzYWx0c2FsdA') =>
  `scrypt:1024:8:1:${salt}:${scryptSync(password, salt, 32, { N: 1024, r: 8, p: 1 }).toString('base64url')}`;
const HASH = hashOf(PASSWORD);

class NextResponse extends Response {
  static json(data, init) { return Response.json(data, init); }
  static next() { return new Response('app', { headers: { 'x-app': '1' } }); }
}

function server(t, extraEnv = {}) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'arvio-password-'));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  const env = {
    NEXT_PUBLIC_SELF_HOSTED: 'true', ARVIO_TRUSTED_NETWORK_SYNC: 'true',
    ARVIO_PASSWORD_HASH: HASH, ACCOUNT_SYNC_DIR: directory, ...extraEnv
  };
  const globals = { process: { env } };
  const auth = load('lib/server/siteAuth.ts', {}, globals);
  const syncMerge = require('../lib/server/accountSync/vendor/syncMerge.js');
  const store = load('lib/server/accountSync/store.ts', { '../siteAuth': auth, './merge': { mergeIntoStored: (_, next) => next }, './vendor/syncMerge': syncMerge }, globals);
  const mocks = {
    'next/server': { NextResponse }, '@/lib/server/siteAuth': auth, '@/lib/server/accountSync/store': store,
    '@/lib/server/accountSync/vendor/syncMerge': syncMerge, '@/lib/server/loginPage': load('lib/server/loginPage.ts')
  };
  const account = load('app/api/account/[action]/route.ts', mocks, globals);
  const site = load('app/api/login/route.ts', mocks, globals);
  const gate = load('middleware.ts', mocks, globals);
  const api = async (action, body = {}, headers = {}) => {
    const response = await account.POST(new Request(`http://arvio.test/api/account/${action}`, {
      method: 'POST', headers, body: JSON.stringify(body)
    }), { params: Promise.resolve({ action }) });
    return { status: response.status, body: await response.json(), headers: response.headers };
  };
  const form = (password, headers = {}) => site.POST(new Request('http://arvio.test/api/login', {
    method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded', ...headers }, body: new URLSearchParams({ password }).toString()
  }));
  const visit = (pathname, headers = {}, method = 'GET') => {
    const request = new Request(`http://arvio.test${pathname}`, { method, headers });
    request.nextUrl = new URL(request.url);
    return gate.middleware(request);
  };
  return { api, form, visit, env, auth, gate };
}

const cookieOf = (response) => response.headers.get('set-cookie').split(';')[0];

test('the gate refuses every page, asset and proxy route without the cookie', async (t) => {
  const { visit } = server(t);
  const page = visit('/', { accept: 'text/html' });
  assert.equal(page.status, 401);
  assert.match(await page.text(), /name="password"/);
  for (const url of ['/api/proxy?url=https://example.com', '/api/tmdb/movie/1', '/api/selfhost-config', '/api/logout', '/api/login/x', '/_next/static/a.js', '/anything']) {
    const response = visit(url);
    assert.equal(response.status, 401, url);
    assert.equal(response.headers.get('x-app'), null);
  }
  assert.equal(visit('/', { accept: 'text/html' }, 'POST').status, 401);
  assert.equal(visit('/', { cookie: 'arvio_site=9999999999.' + 'A'.repeat(43) }).status, 401);
  assert.equal(visit('/version.json').headers.get('x-app'), '1', 'the health check works');
});

test('only routes that check for themselves skip the gate', (t) => {
  const { gate } = server(t);
  const skipped = (url) => !new RegExp(`^${gate.config.matcher[0]}$`).test(url);
  for (const url of ['/api/login', '/api/account/auth-login', '/api/remote/events']) assert.equal(skipped(url), true, url);
  for (const url of ['/', '/api/login/x', '/api/loginx', '/api/account', '/api/proxy', '/api/tmdb/x', '/api/simkl/session', '/x/api/account/y']) assert.equal(skipped(url), false, url);
  const guarded = new Set(['login', 'account', 'remote']);
  const api = path.resolve(__dirname, '../app/api');
  for (const name of guarded) assert.ok(fs.existsSync(path.join(api, name)));
});

test('the right password sets a cookie that opens the site and joins the account', async (t) => {
  const { api, form, visit } = server(t);
  const wrong = await form('nope');
  assert.equal(wrong.headers.get('location'), '/?login=failed');
  assert.equal(wrong.headers.get('set-cookie'), null);
  const right = await form(PASSWORD, { 'x-forwarded-proto': 'https' });
  assert.equal(right.status, 303);
  assert.equal(right.headers.get('location'), '/');
  assert.match(right.headers.get('set-cookie'), /HttpOnly; SameSite=Lax; .*Secure$/);
  assert.doesNotMatch((await form(PASSWORD)).headers.get('set-cookie'), /Secure/, 'plain http on a tailnet still works');
  const cookie = cookieOf(right);
  assert.equal(visit('/api/proxy', { cookie }).headers.get('x-app'), '1');
  assert.equal((await api('auth-login', {}, { cookie })).status, 200);
});

test('the app gets a session only for the password', async (t) => {
  const { api } = server(t);
  assert.deepEqual([(await api('auth-login')).status, (await api('auth-login')).body.error], [401, 'password_required']);
  assert.equal((await api('auth-login', { password: 'nope' })).body.error, 'invalid_password');
  assert.equal((await api('auth-login', { password: { a: 1 } })).status, 401);
  assert.equal((await api('auth-login', { password: 'x'.repeat(9000) })).status, 413);
  const login = await api('auth-login', { password: PASSWORD });
  assert.equal(login.status, 200);
  assert.equal((await api('account-sync-pull', {}, { authorization: `Bearer ${login.body.access_token}` })).status, 200);
  assert.equal((await api('auth-refresh', { refresh_token: login.body.refresh_token })).status, 200);
});

test('setting or changing the password ends every earlier session and cookie', async (t) => {
  const { api, form, visit, env } = server(t, { ARVIO_PASSWORD_HASH: '' });
  const open = (await api('auth-login')).body;
  env.ARVIO_PASSWORD_HASH = HASH;
  assert.equal((await api('account-sync-pull', {}, { authorization: `Bearer ${open.access_token}` })).status, 401);
  assert.equal((await api('auth-refresh', { refresh_token: open.refresh_token })).status, 401);
  const session = (await api('auth-login', { password: PASSWORD })).body;
  const cookie = cookieOf(await form(PASSWORD));
  env.ARVIO_PASSWORD_HASH = hashOf('another password');
  assert.equal((await api('auth-refresh', { refresh_token: session.refresh_token })).status, 401);
  assert.equal(visit('/', { cookie }).status, 401);
  assert.equal((await api('auth-login', {}, { cookie })).status, 401);
});

test('a malformed hash locks the server instead of opening it', async (t) => {
  const { api, visit } = server(t, { ARVIO_PASSWORD_HASH: 'my plain password' });
  assert.equal(visit('/').status, 401);
  assert.equal((await api('auth-login')).status, 401);
  assert.equal((await api('auth-login', { password: 'my plain password' })).status, 401);
});

test('without a password the private network works as before, but Funnel is refused', async (t) => {
  const { api, visit } = server(t, { ARVIO_PASSWORD_HASH: '' });
  const funnel = { 'tailscale-funnel-request': '?1' };
  assert.equal(visit('/').headers.get('x-app'), '1');
  assert.equal((await api('auth-login')).status, 200);
  assert.equal(visit('/', funnel).status, 403);
  assert.equal((await api('auth-login', {}, funnel)).status, 403);
});

test('the hosted service is not gated', (t) => {
  assert.equal(server(t, { NEXT_PUBLIC_SELF_HOSTED: 'false' }).visit('/').headers.get('x-app'), '1');
});

test('guessing is limited per address across both logins, also in parallel', async (t) => {
  const { api, form } = server(t);
  const from = (ip) => ({ 'x-forwarded-for': `1.2.3.4, ${ip}` });
  const results = await Promise.all(Array.from({ length: 15 }, () => api('auth-login', { password: 'nope' }, from('9.9.9.9'))));
  assert.equal(results.filter((r) => r.status === 401).length, 10);
  const blocked = results.find((r) => r.status === 429);
  assert.ok(Number(blocked.headers.get('retry-after')) > 0);
  assert.equal((await form(PASSWORD, from('9.9.9.9'))).headers.get('location'), '/?login=limited');
  assert.equal((await form(PASSWORD, from('8.8.8.8'))).headers.get('location'), '/', 'another address is unaffected');
});

test('the limiter has a server-wide ceiling and recovers after its window', (t) => {
  const { LoginLimiter } = server(t).auth;
  const limiter = new LoginLimiter();
  for (let i = 0; i < 100; i++) assert.equal(limiter.begin(`10.0.0.${i}`, 0), 0);
  assert.equal(limiter.begin('fresh', 0), 900);
  assert.equal(limiter.begin('fresh', 15 * 60 * 1000), 0);
});

test('expired cookies are refused', (t) => {
  const { auth } = server(t);
  const cookie = auth.issueSiteCookie(HASH, 1_800_000_000_000);
  assert.equal(auth.verifySiteCookie(cookie, HASH, 1_800_000_000_000), true);
  assert.equal(auth.verifySiteCookie(cookie, HASH, 1_800_000_000_000 + auth.SITE_COOKIE_TTL_S * 1000), false);
});

test('browsers learn that there is a password, never the hash', () => {
  const m = load('lib/selfhostRuntimeConfig.ts');
  const config = m.serverSelfhostRuntimeConfig({ ARVIO_PASSWORD_HASH: HASH });
  assert.equal(config.passwordProtected, true);
  assert.equal(JSON.stringify(config).includes('scrypt'), false);
  assert.equal(m.serverSelfhostRuntimeConfig({}).passwordProtected, false);
});

test('password:selfhost writes a hash the server accepts and keeps the other settings', async (t) => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'arvio-password-cli-'));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  fs.mkdirSync(path.join(directory, 'scripts'));
  const script = path.join(directory, 'scripts/selfhost.mjs');
  const file = path.join(directory, '.env.local');
  fs.copyFileSync(path.resolve(__dirname, '../scripts/selfhost.mjs'), script);
  fs.writeFileSync(file, 'NEXT_PUBLIC_SELF_HOSTED=true\nARVIO_PASSWORD_HASH=old\nTMDB_API_KEY=abc\n');
  const run = (input) => spawnSync(process.execPath, [script, 'password'], { input, encoding: 'utf8' });
  assert.equal(run('short\n').status, 1);
  assert.match(fs.readFileSync(file, 'utf8'), /=old/);
  const { auth } = server(t);
  assert.equal(run(`${PASSWORD}\n`).status, 0);
  const env = parseEnv(fs.readFileSync(file, 'utf8'));
  assert.equal(env.TMDB_API_KEY, 'abc');
  assert.equal(await auth.verifyPassword(PASSWORD, env.ARVIO_PASSWORD_HASH), true);
  assert.equal(await auth.verifyPassword('nope', env.ARVIO_PASSWORD_HASH), false);
  const generated = run('\n').stdout.match(/password is: (\S+)/)[1];
  assert.equal(await auth.verifyPassword(generated, parseEnv(fs.readFileSync(file, 'utf8')).ARVIO_PASSWORD_HASH), true);
});
