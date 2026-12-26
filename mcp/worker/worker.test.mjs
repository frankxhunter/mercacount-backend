import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { build } from 'esbuild';
import { Miniflare, convertV4MiniflareOptions } from 'miniflare';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { StreamableHTTPClientTransport } from '@modelcontextprotocol/sdk/client/streamableHttp.js';
import { expire } from './proposals.mjs';
import { vault } from './vault.mjs';

const admin = 'a'.repeat(64);
const profile = 'c'.repeat(64);
const master = 'b'.repeat(64);
const base = 'https://mcp.example.test';

test('cifrado autenticado por usuario y registro, con IV distinto en cada escritura', async () => {
  const storage = new Map();
  storage.put = storage.set;
  const a = await vault({ id: 'alice', storage }, master);
  const b = await vault({ id: 'bob', storage }, master);
  const value = { refreshToken: 'solo-para-alice' };
  await a.put('mercadona', value);
  const first = storage.get('mercadona');
  assert.ok(!Buffer.from(first.data).includes(value.refreshToken));
  await a.put('mercadona', value);
  assert.notDeepEqual(storage.get('mercadona').iv, first.iv);
  assert.deepEqual(await a.get('mercadona'), value);
  await assert.rejects(b.get('mercadona'));
  storage.set('mercacount', first);
  await assert.rejects(a.get('mercacount'));
});

function providers() {
  const tokens = new Map(), checks = [];
  const requests = [], writes = [], rotations = [], invalid = new Set(), issued = new Map();
  const product = { id: '23', display_name: 'Arroz', packaging: 'Caja', published: true,
    price_instructions: { selling_method: 0, unit_selector: true } };
  async function mock(request) {
    const { hostname, pathname } = new URL(request.url);
    const mc = hostname === 'api.mercacount.app';
    if (mc && pathname === '/oauth2/introspect') {
      if (request.headers.get('authorization') !== 'Basic ' + btoa('mcp-worker:' + 'd'.repeat(64))) return new Response(null, { status: 401 });
      const token = new URLSearchParams(await request.text()).get('token');
      checks.push(token);
      const data = tokens.get(token);
      if (data === 'offline') return new Response(null, { status: 503 });
      return Response.json(data ?? { active: false });
    }
    if (!mc && hostname !== 'tienda.mercadona.es') return new Response(null, { status: 404 });
    requests.push(`${request.method} ${hostname}${pathname}`);
    if (request.method === 'POST') {
      const body = await request.json();
      const refresh = mc ? body.refreshToken : body.refresh_token;
      const [service, user, n] = refresh.split('-');
      if (service !== (mc ? 'mc' : 'md') || rotations.includes(refresh)) {
        return new Response('respuesta privada', { status: 401 });
      }
      rotations.push(refresh);
      const next = service + '-' + user + '-' + (Number(n) + 1);
      const token = 'access-' + next;
      issued.set('Bearer ' + token, user);
      const legacy = 'header.' + Buffer.from(JSON.stringify({ exp: Date.now() / 1000 + 86400 })).toString('base64url') + '.sig';
      return Response.json(mc ? { token, refreshToken: user === 'legacy' ? legacy : next } :
        { access_token: token, refresh_token: next, customer_id: user });
    }
    const header = request.headers.get('authorization');
    const user = issued.get(header);
    if (!user || invalid.has(header)) return new Response('', { status: 401 });
    if (mc && pathname === '/api/lists') return Response.json([{ id: 1, name: user }]);
    if (mc && pathname === '/api/lists/1/items') return Response.json([
      { id: 1, state: 'active', quantity: 2, product: { externalId: '23', name: 'Arroz', packaging: 'Caja' } },
    ]);
    if (!mc && pathname === '/api/products/23/') return Response.json(product);
    if (!mc && pathname === '/api/customers/' + user + '/cart/') {
      if (request.method === 'PUT') writes.push({ user, body: await request.json() });
      const lines = writes.some(w => w.user === user) ? [{ product, quantity: 2, sources: ['+CT'] }] : [];
      return Response.json({ id: user, lines, version: 1, open_order_id: null });
    }
    return new Response(null, { status: 404 });
  }
  return { mock, tokens, checks, requests, writes, rotations, invalid };
}

async function fixture(t, flags = { CART_WRITE_ENABLED: 'true' }) {
  const api = providers();
  const config = JSON.parse(readFileSync(new URL('./wrangler.jsonc', import.meta.url), 'utf8'));
  const dir = mkdtempSync(join(tmpdir(), 'mc-worker-'));
  const bundle = await build({ entryPoints: ['worker/index.mjs'], bundle: true, format: 'esm',
    platform: 'browser', external: ['node:*'], write: false });
  const start = () => new Miniflare(convertV4MiniflareOptions({
    modules: true, script: bundle.outputFiles[0].text, cf: false,
    compatibilityDate: config.compatibility_date, compatibilityFlags: config.compatibility_flags,
    bindings: { ADMIN_KEY: admin, ENCRYPTION_KEY: master, PROFILE_KEY: profile, MCP_INTROSPECTION_SECRET: 'd'.repeat(64), ...flags },
    durableObjects: { ACCOUNTS: { className: 'Account', useSQLite: true } },
    resourcePersistencePath: dir, isolatedResourcePersistencePath: dir, outboundService: api.mock,
  }));
  let mf = start();
  t.after(async () => { await mf.dispose(); rmSync(dir, { recursive: true, force: true }); });
  const call = (path, key, method = 'GET', body, headers = {}) => mf.dispatchFetch(base + path, {
    method, headers: { Authorization: 'Bearer ' + key, 'Content-Type': 'application/json', ...headers },
    body: body && JSON.stringify(body),
  });
  async function newUser() {
    const result = await call('/admin/users', admin, 'POST');
    assert.equal(result.status, 201);
    assert.equal(result.headers.get('cache-control'), 'no-store');
    return result.json();
  }
  async function link(key, user) {
    for (const [provider, prefix] of [['mercacount', 'mc'], ['mercadona', 'md']]) {
      const r = await call('/account/' + provider, key, 'PUT', { refreshToken: prefix + '-' + user + '-0' });
      assert.deepEqual(await r.json(), { linked: true });
    }
  }
  async function client(key) {
    const c = new Client({ name: 'codex-test', version: '1' });
    await c.connect(new StreamableHTTPClientTransport(new URL(base + '/mcp'), {
      requestInit: { headers: { Authorization: 'Bearer ' + key } },
      fetch: async (url, init) => mf.dispatchFetch(String(url), { ...init, headers: Object.fromEntries(init.headers) }),
    }));
    return (name, args = {}) => c.callTool({ name, arguments: args });
  }
  return { ...api, call, newUser, link, client, url: () => mf.ready, async restart() { await mf.dispose(); mf = start(); } };
}

test('Worker rechaza claves desconocidas, origen web, administración ajena y claves revocadas', async t => {
  const { call, newUser, link } = await fixture(t);
  const { id, apiKey } = await newUser();
  assert.equal((await call('/mcp', 'mc_' + '0'.repeat(64), 'POST')).status, 401);
  assert.equal((await call('/account', admin)).status, 401);
  assert.equal((await call('/admin/users', apiKey, 'POST')).status, 401);
  assert.equal((await call('/admin/users/' + id, apiKey, 'DELETE')).status, 401);
  assert.equal((await call('/account', apiKey, 'GET', null, { Origin: 'https://example.test' })).status, 403);
  assert.equal((await call('/create', apiKey, 'POST')).status, 404);
  assert.equal((await call('/account/mercadona', apiKey, 'PUT', {
    refreshToken: 'example', customerId: 'otro-usuario',
  })).status, 400);
  await link(apiKey, 'alice');
  assert.equal((await call('/mcp', apiKey, 'POST', rpc('mercadona_confirmar_exportacion'))).status, 403);
  const error = await call('/account/mercadona', apiKey, 'PUT', { refreshToken: 'incorrecto' });
  assert.equal(error.status, 400);
  assert.doesNotMatch(await error.text(), /privada|incorrecto/);
  assert.deepEqual(await (await call('/account', apiKey)).json(), { mercacount: true, mercadona: true });
  assert.equal((await call('/admin/users/' + id, admin, 'DELETE')).status, 200);
  assert.equal((await call('/account', apiKey)).status, 401);
});

test('dos clientes HTTP aíslan sesiones, renuevan en paralelo y conservan la rotación tras reiniciar', async t => {
  const f = await fixture(t);
  const { apiKey: a } = await f.newUser(), { apiKey: b } = await f.newUser();
  await Promise.all([f.link(a, 'alice'), f.link(b, 'bob')]);
  const alice = await f.client(a), bob = await f.client(b);
  f.invalid.add('Bearer access-mc-alice-1');
  f.invalid.add('Bearer access-md-alice-1');
  const results = await Promise.all([alice('mercacount_listas'), bob('mercacount_listas'), alice('mercacount_listas')]);
  assert.deepEqual(results.map(r => r.structuredContent.lists[0].name), ['alice', 'bob', 'alice']);
  assert.equal((await alice('mercadona_carrito')).structuredContent.lines.length, 0);
  assert.equal(f.rotations.length, 6);
  await f.restart();
  const next = await f.client(a);
  assert.equal((await next('mercacount_listas')).structuredContent.lists[0].name, 'alice');
  assert.equal((await next('mercadona_carrito')).structuredContent.lines.length, 0);
  assert.equal(f.rotations.length, 6);
  f.invalid.add('Bearer access-md-alice-2');
  await next('mercadona_carrito');
  assert.equal(f.rotations.at(-1), 'md-alice-2');
});

test('vista previa privada y persistente, confirmación explícita de un solo uso y desvinculación', async t => {
  const f = await fixture(t);
  const create = async (id, name) => {
    const path = '/profiles/' + id;
    const r = await f.call(path + '/key', profile, 'POST', { refreshToken: 'mc-' + name + '-0' });
    await f.call(path + '/mercadona', profile, 'PUT', { refreshToken: 'md-' + name + '-0' });
    return (await r.json()).apiKey;
  };
  const a = await create(12, 'alice'), b = await create(34, 'bob');
  const alice = await f.client(a), bob = await f.client(b);
  const prepare = 'mercadona_preparar_exportacion', confirm = 'mercadona_confirmar_exportacion';
  const { previewId } = (await alice(prepare, { listId: 1 })).structuredContent;
  const args = { previewId, confirmar: true };
  assert.ok((await bob(confirm, args)).isError);
  assert.ok((await alice(confirm, { previewId, confirmar: false })).isError);
  assert.ok((await alice(confirm, args)).isError);
  const review = '/proposals/' + previewId;
  assert.equal((await f.call('/profiles/34' + review, profile)).status, 404);
  assert.equal((await f.call('/profiles/12' + review, a, 'POST', { approved: true })).status, 401);
  assert.deepEqual(f.writes, []);
  assert.equal((await f.call('/profiles/12' + review, profile, 'POST', { approved: true })).status, 200);
  await f.restart();
  const resumed = await f.client(a);
  const results = await Promise.all([resumed(confirm, args), resumed(confirm, args)]);
  assert.equal(results.filter(r => !r.isError).length, 1);
  assert.deepEqual(f.writes.map(w => w.user), ['alice']);
  const other = await f.client(b);
  const pending = (await other(prepare, { listId: 1 })).structuredContent;
  for (const provider of ['mercadona', 'mercacount']) {
    assert.equal((await f.call('/profiles/34/' + provider, profile, 'DELETE')).status, 200);
  }
  assert.ok((await other('mercacount_listas')).isError);
  assert.ok((await other('mercadona_carrito')).isError);
  await linkSession(f, '/profiles/34', 'mercacount', 'mc-carol-0');
  await linkSession(f, '/profiles/34', 'mercadona', 'md-carol-0');
  assert.ok((await other(confirm, { previewId: pending.previewId, confirmar: true })).isError);
  assert.equal(f.writes.length, 1);
});

test('la utilidad de terminal permite configurar y retirar sesiones sin mostrar los tokens', async t => {
  const f = await fixture(t);
  const { apiKey } = await f.newUser();
  const env = {
    MCP_URL: (await f.url()).origin, MERCACOUNT_MCP_TOKEN: apiKey, MERCACOUNT_REFRESH_TOKEN: 'mc-alice-0',
  };
  const run = async (...args) => {
    const { stdout } = await promisify(execFile)(process.execPath, ['worker/manage.mjs', ...args], { env });
    assert.ok(!stdout.includes(apiKey) && !stdout.includes(env.MERCACOUNT_REFRESH_TOKEN));
    return stdout;
  };
  await run('vincular', 'mercacount');
  assert.match(await run('estado'), /mercacount: true/);
  await run('desvincular', 'mercacount');
  assert.match(await run('estado'), /mercacount: false/);
});

test('Perfil gestiona una clave por usuario, sin dar permisos de gestión al cliente MCP', async t => {
  const f = await fixture(t);
  const a = '/profiles/12', b = '/profiles/34';
  const empty = { active: false, mercacount: false, mercadona: false };
  const state = async path => (await f.call(path, profile)).json();
  assert.deepEqual(await state(a), empty);
  assert.equal((await f.call(a, admin)).status, 401);
  assert.equal((await f.call(a, profile, 'GET', null, { Origin: 'https://www.mercacount.app' })).status, 403);
  const create = (user, token) => f.call(user + '/key', profile, 'POST', { refreshToken: token });
  await profileReply(await f.call(`${a}/key`, profile, 'POST'), { error: 'Se requiere un objeto JSON.' }, 400);
  await profileReply(await create(a, ''), { error: 'Comprueba los datos de vinculación.' }, 400);
  assert.deepEqual(await state(a), empty);
  assert.deepEqual(f.requests, []);
  assert.equal((await create(a, 'bad')).status, 400);
  assert.deepEqual(await state(a), empty);
  const results = await Promise.all([create(a, 'mc-alice-0'), create(a, 'mc-alice-10')]);
  assert.deepEqual(results.map(r => r.status).sort(), [200, 409]);
  const { apiKey } = await results.find(r => r.ok).json();
  const linked = { active: true, suffix: apiKey.slice(-6), mercacount: true, mercadona: false };
  assert.deepEqual(await state(a), linked);
  assert.deepEqual(await state(b), empty);
  assert.equal((await f.call(a, apiKey)).status, 401);
  assert.equal((await f.call('/account', apiKey)).status, 401);
  assert.equal((await f.call('/mcp', apiKey.slice(0, -64) + '0'.repeat(64), 'POST', {}, {
    'X-Key-Hash': 'x', 'X-Owner': 'y',
  })).status, 401);
  assert.equal((await f.call(a + '/mercadona', profile, 'PUT', { refreshToken: 'md-alice-0' })).status, 200);
  assert.equal((await f.call(a + '/mercadona', profile, 'PUT', { refreshToken: 'bad' })).status, 400);
  await f.restart();
  assert.deepEqual(await state(a), { ...linked, mercadona: true });
  const call = await f.client(apiKey);
  assert.equal((await call('mercacount_listas')).structuredContent.lists[0].name, 'alice');
  const preview = (await call('mercadona_preparar_exportacion', { listId: 1 })).structuredContent;
  await f.call(a + '/mercacount', profile, 'DELETE');
  assert.deepEqual(await state(a), { ...linked, mercacount: false, mercadona: true });
  assert.ok((await call('mercacount_listas')).isError);
  await f.call(a + '/mercacount', profile, 'PUT', { refreshToken: 'mc-alice-20' });
  assert.ok((await call('mercadona_confirmar_exportacion', { previewId: preview.previewId, confirmar: true })).isError);
  await f.call(a + '/mercadona', profile, 'DELETE');
  assert.deepEqual(await state(a), linked);
  await f.call(a + '/key', profile, 'DELETE');
  assert.deepEqual(await state(a), { ...empty, mercacount: true });
  assert.equal((await f.call('/mcp', apiKey, 'POST')).status, 401);
  const next = await profileKeyReply(await f.call(`${a}/key`, profile, 'POST'), { ...empty, mercacount: true });
  assert.notEqual(next, apiKey);
  assert.equal((await f.call('/mcp', apiKey, 'POST')).status, 401);
  assert.deepEqual(f.writes, []);
});

const emptyProfile = { active: false, mercacount: false, mercadona: false };
const bothSessions = { ...emptyProfile, mercacount: true, mercadona: true };

async function profileReply(response, expected, status = 200) {
  assert.equal(response.status, status);
  assert.equal(response.headers.get('cache-control'), 'no-store');
  assert.deepEqual(await response.json(), expected);
}

async function profileKeyReply(response, expected) {
  assert.equal(response.status, 200);
  assert.equal(response.headers.get('cache-control'), 'no-store');
  const { apiKey, ...state } = await response.json();
  assert.match(apiKey, /^mc_[a-f0-9]{64}_[a-f0-9]{64}$/);
  assert.deepEqual(state, { ...expected, active: true, suffix: apiKey.slice(-6) });
  return apiKey;
}

async function assertUnauthorized(response) {
  assert.equal(response.status, 401);
  assert.equal(response.headers.get('www-authenticate'), 'Bearer');
  assert.equal(await response.text(), '');
}

async function assertPreviewGone(f, client, previewId) {
  const before = f.requests.slice();
  const result = await client('mercadona_confirmar_exportacion', { previewId, confirmar: true });
  assert.equal(result.isError, true);
  assert.deepEqual(result.content, [{ type: 'text', text: 'Vista previa caducada, sustituida o ya utilizada. Prepara otra.' }]);
  assert.deepEqual(f.requests, before);
  assert.deepEqual(f.writes, []);
}

const linkSession = (f, root, provider, refreshToken) =>
  f.call(`${root}/${provider}`, profile, 'PUT', { refreshToken });

async function preparePreview(client) {
  const result = await client('mercadona_preparar_exportacion', { listId: 1 });
  assert.ok(result.structuredContent?.previewId);
  return result.structuredContent.previewId;
}

async function bootstrapProfile(f, root, seed = 0) {
  const key = await profileKeyReply(await f.call(`${root}/key`, profile, 'POST', {
    refreshToken: `mc-alice-${seed}`,
  }), { ...emptyProfile, mercacount: true });
  await profileReply(await linkSession(f, root, 'mercadona', `md-alice-${seed}`), {
    ...bothSessions, active: true, suffix: key.slice(-6),
  });
  return key;
}

test('Solo se puede renovar una sesión corta existente al autorizar', async t => {
  const f = await fixture(t);
  const root = '/profiles/12';
  const renew = () => linkSession(f, root, 'renew-mercacount', 'mc-alice-0');
  assert.equal((await renew()).status, 409);
  await linkSession(f, root, 'mercacount', 'mc-legacy-0');
  assert.equal((await (await f.call(root, profile, 'GET')).json()).renewMercaCount, true);
  await profileReply(await renew(), { ...emptyProfile, mercacount: true });
  assert.equal((await renew()).status, 409);
});

test('Perfil vincula y desvincula cada proveedor sin una clave activa', async t => {
  const f = await fixture(t);
  const root = '/profiles/12';
  const mcOnly = { ...emptyProfile, mercacount: true };
  const mdOnly = { ...emptyProfile, mercadona: true };
  await profileReply(await linkSession(f, root, 'mercacount', 'mc-alice-0'), mcOnly);
  await profileReply(await linkSession(f, root, 'mercadona', 'md-alice-0'), bothSessions);
  await f.restart();
  const before = f.requests.slice();
  await profileReply(await f.call(root, profile), bothSessions);
  await profileReply(await f.call(`${root}/mercadona`, profile, 'DELETE'), mcOnly);
  await profileReply(await f.call(`${root}/mercacount`, profile, 'DELETE'), emptyProfile);
  await profileReply(await f.call(root, profile), emptyProfile);
  assert.deepEqual(f.requests, before);
  await profileReply(await linkSession(f, root, 'mercadona', 'md-alice-10'), mdOnly);
  const after = f.requests.slice();
  await profileReply(await f.call(`${root}/mercacount`, profile, 'DELETE'), mdOnly);
  assert.deepEqual(f.requests, after);
});

test('Perfil emite una clave sin relink y conserva sesiones al revocarla', async t => {
  const f = await fixture(t);
  const root = '/profiles/12';
  const key = await bootstrapProfile(f, root);
  const client = await f.client(key);
  const previewId = await preparePreview(client);
  const before = f.requests.slice();
  await profileReply(await f.call(`${root}/key`, profile, 'POST', { refreshToken: 'mc-other-0' }),
    { error: 'Ya hay una clave activa.' }, 409);
  await profileReply(await f.call(root, profile), { ...bothSessions, active: true, suffix: key.slice(-6) });
  assert.deepEqual(f.requests, before);
  await profileReply(await f.call(`${root}/key`, profile, 'DELETE'), bothSessions);
  await assertUnauthorized(await f.call('/mcp', key, 'POST'));
  await f.restart();
  await profileReply(await f.call(root, profile), bothSessions);
  const keyPath = `${root}/key`;
  const conflict = { error: 'Ya hay una sesión de MercaCount vinculada. Envía la solicitud sin cuerpo.' };
  const rejected = async (body, status, expected, headers) => {
    await profileReply(await f.call(keyPath, profile, 'POST', body, headers), expected, status);
    await profileReply(await f.call(root, profile), bothSessions);
    assert.deepEqual(f.requests, before);
  };
  await rejected({ refreshToken: 'mc-other-0' }, 409, conflict);
  await rejected({}, 409, conflict);
  await rejected(['mc-other-0'], 400, { error: 'Se requiere un objeto JSON.' });
  await rejected({ refreshToken: 'mc-other-0' }, 400, { error: 'Se requiere JSON.' }, { 'Content-Type': 'text/plain' });
  const next = await profileKeyReply(await f.call(keyPath, profile, 'POST', undefined, {
    'Content-Type': '',
  }), bothSessions);
  assert.notEqual(next, key);
  assert.equal(next.split('_')[1], key.split('_')[1]);
  await assertUnauthorized(await f.call('/mcp', key, 'POST'));
  const replacement = await f.client(next);
  assert.deepEqual(f.requests, before);
  await assertPreviewGone(f, replacement, previewId);
  assert.equal((await replacement('mercacount_listas')).structuredContent.lists[0].name, 'alice');
  assert.equal((await replacement('mercadona_carrito')).structuredContent.lines.length, 0);
  assert.deepEqual(f.rotations, ['mc-alice-0', 'md-alice-0']);
});

test('Perfil invalida la propuesta al desvincular sin revocar el acceso', async t => {
  const f = await fixture(t);
  const root = '/profiles/12';
  const key = await bootstrapProfile(f, root);
  const client = await f.client(key);
  const previewId = await preparePreview(client);
  const before = f.requests.slice();
  await profileReply(await f.call(`${root}/mercadona`, profile, 'DELETE'), {
    active: true, suffix: key.slice(-6), mercacount: true, mercadona: false,
  });
  assert.deepEqual(f.requests, before);
  await assertPreviewGone(f, client, previewId);
  assert.equal((await client('mercacount_listas')).structuredContent.lists[0].name, 'alice');
  assert.equal((await client('mercadona_carrito')).isError, true);
});

test('Perfil desconecta todo solo por el canal privado y sin llamar a proveedores', async t => {
  const f = await fixture(t);
  const root = '/profiles/12';
  const key = await bootstrapProfile(f, root);
  const client = await f.client(key);
  const previewId = await preparePreview(client);
  const before = f.requests.slice();
  for (const other of [admin, key]) await assertUnauthorized(await f.call(root, other, 'DELETE'));
  await profileReply(await f.call(root, profile, 'POST'), { error: 'Operación no admitida.' }, 405);
  await profileReply(await f.call(root, profile), { ...bothSessions, active: true, suffix: key.slice(-6) });
  assert.deepEqual(f.requests, before);
  await profileReply(await f.call(root, profile, 'DELETE'), emptyProfile);
  await f.restart();
  await profileReply(await f.call(root, profile), emptyProfile);
  await assertUnauthorized(await f.call('/mcp', key, 'POST'));
  await profileReply(await f.call(root, profile, 'DELETE'), emptyProfile);
  assert.deepEqual(f.requests, before);
  const next = await bootstrapProfile(f, root, 10);
  await assertPreviewGone(f, await f.client(next), previewId);
});

const discovery = '/.well-known/oauth-protected-resource/mcp';
const issuer = 'https://api.mercacount.app';
const resource = 'https://www.mercacount.app/mcp';
const rpc = name => ({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name, arguments: {} } });
function grant(f, user, client, scope = 'lists:read cart:read cart:write') {
  const token = (user + client).padEnd(64, 'x');
  f.tokens.set(token, {
    active: true, sub: user, iss: issuer, aud: [resource], exp: Math.floor(Date.now() / 1000) + 600,
    token_type: 'Bearer', client_name: client, client_id: client, authorization_id: user + '-' + client, scope,
  });
  return token;
}

test('descubrimiento, validación de introspección, permisos mínimos y desactivación sin perder sesiones', async t => {
  const flags = { OAUTH_ENABLED: 'true' };
  const f = await fixture(t, flags);
  const missing = await f.call('/mcp', '', 'POST', rpc('mercadona_carrito'));
  assert.equal(missing.status, 401);
  assert.equal(missing.headers.get('www-authenticate'), 'Bearer resource_metadata="https://www.mercacount.app' + discovery + '", scope="lists:read"');
  assert.deepEqual(await (await f.call(discovery)).json(), {
    resource, authorization_servers: [issuer], scopes_supported: ['lists:read'],
  });
  const a = grant(f, '12', 'alpha', 'lists:read');
  const discoveryResponse = await f.call('/mcp', a, 'POST', { jsonrpc: '2.0', id: 1, method: 'tools/list' },
    { Accept: 'application/json, text/event-stream' });
  const tools = (await discoveryResponse.json()).result.tools;
  assert.equal(tools.length, 6);
  const comparison = tools.find(tool => tool.name === 'mercacount_comparar_precios');
  assert.equal(comparison.annotations.readOnlyHint, true);
  assert.deepEqual(comparison._meta.securitySchemes, [{ type: 'oauth2', scopes: ['lists:read'] }]);
  assert.ok(!tools.some(tool => tool.name === 'mercadona_confirmar_exportacion'));
  assert.deepEqual(tools.find(tool => tool.name === 'mercadona_preparar_exportacion')._meta.securitySchemes,
    [{ type: 'oauth2', scopes: ['lists:read', 'cart:read'] }]);
  const data = f.tokens.get(a);
  for (const invalid of [{ active: false }, { iss: 'other' }, { aud: ['other'] }, { exp: 1 },
    { token_type: 'refresh_token' }, { sub: '0' }, { client_id: '' }, { authorization_id: '' }, { scope: '*' }]) {
    f.tokens.set(a, { ...data, ...invalid });
    assert.equal((await f.call('/mcp', a, 'POST', rpc('mercacount_listas'))).status, 401);
  }
  f.tokens.set(a, data);
  const unlinked = await f.client(a);
  for (const [tool, args] of [['mercadona_carrito', {}], ['mercadona_preparar_exportacion', { listId: 1 }]]) {
    const denied = await unlinked(tool, args);
    assert.equal(denied.isError, true);
    assert.match(denied.content[0].text, /Vincula Mercadona/);
    assert.equal(denied._meta, undefined);
  }
  assert.equal((await f.call('/mcp', a, 'POST', rpc('mercadona_confirmar_exportacion'))).status, 403);
  assert.deepEqual(f.requests, []);
  const key = await bootstrapProfile(f, '/profiles/12');
  const client = await f.client(a);
  assert.ok((await client('mercacount_listas')).structuredContent);
  f.tokens.set(a, 'offline');
  assert.equal((await f.call('/mcp', a, 'POST', rpc('mercacount_listas'))).status, 503);
  const personal = await f.client(key);
  assert.ok((await personal('mercacount_listas')).structuredContent);
  const readonly = (await personal('mercadona_preparar_exportacion', { listId: 1 })).structuredContent;
  assert.equal(readonly.previewId, null);
  assert.equal(readonly.reviewUrl, undefined);
  assert.equal((await f.call('/mcp', key, 'POST', rpc('mercadona_confirmar_exportacion'))).status, 403);
  flags.OAUTH_ENABLED = 'false';
  await f.restart();
  assert.equal((await f.call(discovery)).status, 404);
  assert.equal((await f.call('/mcp', a, 'POST')).status, 401);
  assert.ok((await (await f.client(key))('mercacount_listas')).structuredContent);
});

test('dos aplicaciones por perfil, cancelación, retirada individual, aprobación y consumo único', async t => {
  const f = await fixture(t, { OAUTH_ENABLED: 'true', CART_WRITE_ENABLED: 'true' });
  for (const [id, name] of [['12', 'alice'], ['34', 'bob']]) {
    const root = '/profiles/' + id;
    await linkSession(f, root, 'mercacount', 'mc-' + name + '-0');
    await linkSession(f, root, 'mercadona', 'md-' + name + '-0');
    assert.equal((await f.call(root + '/mercacount', profile, 'PUT', { refreshToken: 'bad' }, { 'If-None-Match': '*' })).status, 409);
    const a = grant(f, id, 'alpha'), b = grant(f, id, 'beta');
    const one = await f.client(a), two = await f.client(b);
    for (const client of [one, two]) assert.equal((await client('mercacount_listas')).structuredContent.lists[0].name, name);
    const preview = (await one('mercadona_preparar_exportacion', { listId: 1 })).structuredContent;
    assert.ok(preview.reviewUrl.endsWith('/' + preview.previewId));
    const review = root + '/proposals/';
    const proposal = await (await f.call(review + preview.previewId, profile)).json();
    assert.equal(proposal.clientName, 'alpha');
    assert.deepEqual(proposal.changes, [{ name: 'Arroz', current: 0, add: 2, quantity: 2 }]);
    const decide = (uuid, approved) => f.call(review + uuid, profile, 'POST', { approved });
    const confirm = (client, previewId) => client('mercadona_confirmar_exportacion', { previewId, confirmar: true });
    assert.equal((await decide(preview.previewId, false)).status, 200);
    assert.ok((await confirm(one, preview.previewId)).isError);
    const first = await preparePreview(one), second = await preparePreview(two);
    assert.equal((await decide(second, true)).status, 200);
    assert.ok((await confirm(one, second)).isError);
    f.tokens.delete(a);
    await f.call(root + '/grants/' + id + '-alpha', profile, 'DELETE');
    assert.equal((await f.call(review + first, profile)).status, 404);
    assert.equal((await f.call('/mcp', a, 'POST', rpc('mercacount_listas'))).status, 401);
    const before = f.checks.length;
    const results = await Promise.all([confirm(two, second), confirm(two, second)]);
    // Verificar ambas solicitudes y revalidar justo antes del único PUT.
    assert.deepEqual(f.checks.slice(before), [b, b, b]);
    assert.equal(results.filter(r => !r.isError).length, 1);
    assert.equal(f.writes.filter(w => w.user === name).length, 1);
  }
});

test('la alarma elimina propuestas caducadas y conserva las vigentes de otros clientes', async () => {
  const now = Date.now();
  const data = new Map([['proposal:alpha:1', { expires: now - 1 }], ['proposal:beta:2', { expires: now + 60000 }]]);
  let alarm;
  await expire({
    list: () => data, delete: key => data.delete(key), setAlarm: time => { alarm = time; },
  }, data);
  assert.deepEqual([...data.keys()], ['proposal:beta:2']);
  assert.equal(alarm, now + 60000);
});

test('sustituir la sesión de tienda invalida una propuesta aprobada', async t => {
  const f = await fixture(t);
  const root = '/profiles/12';
  const client = await f.client(await bootstrapProfile(f, root));
  const previewId = await preparePreview(client);
  const path = root + '/proposals/' + previewId;
  assert.equal((await f.call(path, profile, 'POST', { approved: true })).status, 200);
  assert.equal((await linkSession(f, root, 'mercadona', 'md-alice-10')).status, 200);
  assert.equal((await f.call(path, profile)).status, 404);
  await assertPreviewGone(f, client, previewId);
});

test('ChatGPT puede solicitar escritura desde una vista previa de solo lectura sin aplicar cambios', async t => {
  const f = await fixture(t, { OAUTH_ENABLED: 'true', CART_WRITE_ENABLED: 'true' });
  await bootstrapProfile(f, '/profiles/12');
  const token = grant(f, '12', 'chat', 'lists:read cart:read');
  const tool = 'mercadona_solicitar_aprobacion';
  const response = await f.call('/mcp', token, 'POST', { jsonrpc: '2.0', id: 1, method: 'tools/list' },
    { Accept: 'application/json, text/event-stream' });
  const descriptor = (await response.json()).result.tools.find(t => t.name === tool);
  assert.deepEqual(descriptor.securitySchemes, [{ type: 'oauth2', scopes: ['lists:read', 'cart:read', 'cart:write'] }]);
  assert.deepEqual(descriptor._meta.securitySchemes, descriptor.securitySchemes);
  const call = await f.client(token);
  const preview = (await call('mercadona_preparar_exportacion', { listId: 1 })).structuredContent;
  assert.equal(preview.previewId, null);
  assert.equal(preview.missingScope, 'cart:write');
  assert.ok(preview.nextStep.includes(tool));
  const before = f.requests.length;
  const denied = await call(tool, { listId: 1 });
  assert.equal(denied.isError, true);
  assert.match(denied._meta['mcp/www_authenticate'][0], /error="insufficient_scope".*scope="lists:read cart:read cart:write".*error_description=/);
  assert.equal(f.requests.length, before);
  const blocked = await call('mercadona_confirmar_exportacion', { previewId: crypto.randomUUID(), confirmar: true });
  assert.equal(blocked.isError, true);
  assert.match(blocked._meta['mcp/www_authenticate'][0], /cart:write/);
  const authorized = await f.client(grant(f, '12', 'chat2'));
  const proposal = (await authorized(tool, { listId: 1 })).structuredContent;
  assert.ok(proposal.reviewUrl.endsWith('/' + proposal.previewId));
  assert.ok((await authorized('mercadona_confirmar_exportacion', { previewId: proposal.previewId, confirmar: true })).isError);
  assert.equal(f.writes.length, 0);
});

test('la edición de listas requiere OAuth independiente y ofrece ampliar el permiso', async t => {
  const f = await fixture(t, { OAUTH_ENABLED: 'true', LIST_WRITE_ENABLED: 'true' });
  const key = await bootstrapProfile(f, '/profiles/12');
  const read = grant(f, '12', 'read');
  const name = 'mercacount_preparar_cambios';
  const input = { listId: 1, operationId: 'recipe', changes: [{ op: 'ensure', productId: 1, quantity: 2 }] };
  const call = await f.client(read);
  const challenge = await call(name, input);
  assert.equal(challenge.isError, true);
  assert.match(challenge._meta['mcp/www_authenticate'][0], /scope="lists:read cart:read cart:write lists:write"/);
  assert.equal((await f.call('/mcp', key, 'POST', rpc(name))).status, 403);
  const result = await f.call('/mcp', read, 'POST', { jsonrpc: '2.0', id: 1, method: 'tools/list' },
    { Accept: 'application/json, text/event-stream' });
  const tools = (await result.json()).result.tools;
  for (const n of [name, 'mercacount_estado_cambios']) {
    const tool = tools.find(t => t.name === n);
    assert.deepEqual(tool.securitySchemes, [{ type: 'oauth2', scopes: ['lists:read', 'lists:write'] }]);
    assert.deepEqual(tool.securitySchemes, tool._meta.securitySchemes);
  }
  assert.ok(!tools.some(t => t.name === 'mercadona_confirmar_exportacion'));
  assert.equal((await (await f.call('/profiles/12/list-write', profile)).json()).enabled, true);
  assert.deepEqual(f.writes, []);
});

test('conexión inicial con ambas listas y ampliación para Mercadona solo tras vincular', async t => {
  const f = await fixture(t, { OAUTH_ENABLED: 'true', CART_WRITE_ENABLED: 'true', LIST_WRITE_ENABLED: 'true' });
  assert.deepEqual((await (await f.call(discovery)).json()).scopes_supported, ['lists:read', 'lists:write']);
  for (const body of [{ method: 'initialize' }, rpc('mercacount_listas'), rpc('mercadona_carrito')]) {
    const first = await f.call('/mcp', '', 'POST', body);
    assert.equal(first.status, 401);
    assert.match(first.headers.get('www-authenticate'), /scope="lists:read lists:write"$/);
  }
  await linkSession(f, '/profiles/12', 'mercacount', 'mc-alice-0');
  const client = await f.client(grant(f, '12', 'chat', 'lists:read lists:write'));
  assert.ok((await client('mercacount_listas')).structuredContent);
  const missing = await client('mercadona_solicitar_aprobacion', { listId: 1 });
  assert.match(missing.content[0].text, /Vincula Mercadona/);
  assert.equal(missing._meta, undefined);
  await linkSession(f, '/profiles/12', 'mercadona', 'md-alice-0');
  const before = f.requests.length;
  const read = await client('mercadona_carrito');
  assert.match(read._meta['mcp/www_authenticate'][0], /scope="lists:read lists:write cart:read"/);
  const exportRequest = await client('mercadona_solicitar_aprobacion', { listId: 1 });
  assert.match(exportRequest._meta['mcp/www_authenticate'][0], /scope="lists:read lists:write cart:read cart:write"/);
  assert.equal(f.requests.length, before);
  assert.deepEqual(f.writes, []);
});
