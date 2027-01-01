import test from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { spawnSync } from 'node:child_process';
import { closeSync, mkdtempSync, openSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { InMemoryTransport } from '@modelcontextprotocol/sdk/inMemory.js';
import { mercacount, mercadona } from './clients.mjs';
import { sessionStore } from './session.mjs';
import { createServer } from './mcp.mjs';
import { exportList } from './export.mjs';
import { transfer } from './transfer.mjs';

const env = { MERCACOUNT_TOKEN: 'mc', MERCADONA_TOKEN: 'md', MERCADONA_CUSTOMER_ID: 'abc-123', MERCADONA_DEVICE_ID: 'device' };
const lists = 'https://api.mercacount.app/api/lists';
const store = 'https://tienda.mercadona.es/api';
const cartUrl = store + '/customers/abc-123/cart/';
const product = id => ({
  id, display_name: 'Producto ' + id, packaging: 'Caja', published: true, limit: 99,
  price_instructions: { selling_method: 0, unit_selector: true },
});
const item = (id, externalId, quantity, state = 'active') => ({
  id, state, quantity, addedBy: 23, participantIds: [17],
  product: { id: 888, externalId, name: 'Producto ' + externalId, packaging: 'Caja' },
});
const line = (id, quantity, sources = ['+RP']) => ({ product: product(id), quantity, sources });

function fixture() {
  const data = {
    items: [item(1, '12', 2), item(2, '12', 1), item(3, '23.2', 4), item(4, '90', 2, 'scheduled')],
    cart: { id: 'my-cart', version: 3, open_order_id: null, lines: [line('12', 1), line('47', 0.5)] },
    writes: [], products: new Map(),
  };
  async function mock(url, options) {
    const { method, headers, body, redirect } = options;
    assert.equal(redirect, 'error');
    if (url.startsWith(lists)) {
      assert.equal(headers.Authorization, 'Bearer mc');
      assert.equal(method, 'GET');
      if (url === lists) return Response.json([{ id: 9, name: 'Casa', createdBy: 12 }]);
      if (url === lists + '/9/comparison?policy=standard&stores=carrefour%2Cdia') return Response.json({
        name: 'Compra', stores: ['carrefour', 'dia'], advisoryStores: { carrefour: 'national' }, rankedStores: [], lidlStore: null, diaPartial: true,
        totals: { carrefour: { count: 0, cents: 0 }, dia: { count: 0, cents: 0 } },
        compared: 0, originalCents: 0, mercadonaCents: 0, lidlCents: 0, optimizedCents: 0, lines: [],
      });
      if (url === lists + '/9/comparison?policy=standard') return Response.json({
        name: 'Casa', lidlStore: 'Cuenca', compared: 0, originalCents: 0, mercadonaCents: 0, lidlCents: 0, optimizedCents: 0,
        lines: [{ itemId: 1, original: { product: { id: 1, name: 'Pan', store: 'mercadona' }, quantity: 1, totalCents: 99,
          size: null, perUnitCents: 0 }, match: { selected: null, status: 'missing' } }],
      });
      assert.equal(url, lists + '/9/items');
      return Response.json(data.items);
    }
    assert.equal(headers.Authorization, 'Bearer md');
    assert.equal(headers['X-Customer-Device-Id'], 'device');
    if (url === cartUrl) {
      if (method === 'PUT') {
        const payload = JSON.parse(body);
        data.writes.push(payload);
        if (data.fail) throw new Error('red: secreto');
        if (!data.ignore) {
          data.cart.version++;
          data.cart.lines = payload.lines.map(l => line(l.product_id, l.quantity, l.sources));
        }
      } else assert.equal(method, 'GET');
      return Response.json(data.cart);
    }
    assert.equal(method, 'GET');
    const id = new URL(url).pathname.split('/')[3];
    assert.equal(url, store + '/products/' + id + '/?lang=es');
    const result = data.products.has(id) ? data.products.get(id) : product(id);
    return result ? Response.json(result) : new Response('', { status: 404 });
  }
  const source = mercacount(env, mock);
  const shop = mercadona(env, mock);
  return Object.assign(data, { source, shop, exporter: transfer(source, shop) });
}

test('el servidor stdio arranca desde otro directorio y anuncia las seis herramientas', t => {
  const dir = mkdtempSync(join(tmpdir(), 'mercacount-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const input = join(dir, 'in');
  const output = join(dir, 'out');
  const requests = [
    { id: 1, method: 'initialize', params: {
      protocolVersion: '2025-11-25', capabilities: {}, clientInfo: { name: 'test', version: '1' },
    } },
    { method: 'notifications/initialized' },
    { id: 2, method: 'tools/list' },
  ];
  writeFileSync(input, requests.map(r => JSON.stringify({ jsonrpc: '2.0', ...r }) + '\n').join(''));
  const stdin = openSync(input, 'r');
  const stdout = openSync(output, 'w');
  const child = spawnSync(process.execPath, [fileURLToPath(new URL('./server.mjs', import.meta.url))], {
    cwd: dir, stdio: [stdin, stdout, 'inherit'], timeout: 10_000,
    env: { MERCACOUNT_ORIGIN: 'https://api.mercacount.app' },
  });
  closeSync(stdin);
  closeSync(stdout);
  assert.ifError(child.error);
  assert.equal(child.status, 0);
  const responses = readFileSync(output, 'utf8').trim().split('\n').map(line => JSON.parse(line));
  assert.equal(responses.find(r => r.id === 1).result.serverInfo.name, 'mercacount');
  const { tools } = responses.find(r => r.id === 2).result;
  assert.equal(tools.length, 7);
  assert.deepEqual(tools.filter(tool => !tool.annotations.readOnlyHint).map(tool => tool.name),
    ['mercadona_confirmar_exportacion']);
});

test('sesión MCP completa con lista compartida, variantes, confirmación y lectura posterior', async t => {
  const f = fixture();
  const server = createServer(f);
  const client = new Client({ name: 'test', version: '1' });
  const [a, b] = InMemoryTransport.createLinkedPair();
  await Promise.all([client.connect(a), server.connect(b)]);
  t.after(() => client.close());
  const call = (name, args = {}) => client.callTool({ name, arguments: args });
  assert.deepEqual((await call('mercacount_listas')).structuredContent.lists, [{ id: 9, name: 'Casa' }]);
  const { items } = (await call('mercacount_articulos', { listId: 9 })).structuredContent;
  assert.equal(items.length, 3);
  const report = (await call('mercacount_comparar_precios', { listId: 9 })).structuredContent;
  assert.equal(report.pending, 1);
  assert.equal(report.lines[0].cheapestStore, null);
  assert.equal(report.reviewUrl, 'https://www.mercacount.app/lists/9/comparison?policy=standard');
  const online = (await call('mercacount_comparar_precios', { listId: 9, stores: ['carrefour', 'dia'] })).structuredContent;
  assert.equal(online.diaPartial, true);
  assert.deepEqual(online.rankedStores, []);
  assert.equal(online.advisoryStores.carrefour, 'national');
  assert.equal(online.totals.carrefour.count, 0);
  assert.match(online.reviewUrl, /stores=carrefour%2Cdia/);
  assert.equal(items[0].participantIds, undefined);
  assert.equal((await call('mercadona_carrito')).structuredContent.lines.length, 2);
  const preview = await call('mercadona_preparar_exportacion', { listId: 9 });
  const { previewId, changes } = preview.structuredContent;
  assert.deepEqual(changes.map(x => x.add), [2, 4]);
  const confirm = 'mercadona_confirmar_exportacion';
  assert.ok((await call(confirm, { previewId, confirmar: false })).isError);
  assert.equal(f.writes.length, 0);
  const result = await call(confirm, { previewId, confirmar: true });
  assert.equal(result.structuredContent.cart.lines.length, 3);
  assert.deepEqual(f.writes, [{ id: 'my-cart', version: 3, lines: [
    { product_id: '12', quantity: 3, sources: ['+RP'] },
    { product_id: '47', quantity: 0.5, sources: ['+RP'] },
    { product_id: '23.2', quantity: 4, sources: ['+CT'] },
  ] }]);
  assert.ok((await call(confirm, { previewId, confirmar: true })).isError);
  assert.equal((await f.exporter.preview(9)).previewId, null);
  assert.equal(f.writes.length, 1);
});

test('sin tokens no realiza ninguna solicitud', async () => {
  let calls = 0;
  const mock = async () => { calls++; };
  await assert.rejects(mercacount({}, mock).lists(), /MERCACOUNT_TOKEN/);
  await assert.rejects(mercadona({}, mock).cart(), /MERCADONA_TOKEN/);
  assert.equal(calls, 0);
});

test('acepta Bearer y avisa al caducar sin iniciar sesión ni reintentar', async () => {
  let calls = 0;
  const client = mercacount({ MERCACOUNT_TOKEN: ' Bearer mc ' }, async (url, opts) => {
    calls++;
    assert.equal(url, lists);
    assert.equal(opts.headers.Authorization, 'Bearer mc');
    assert.equal(opts.method, 'GET');
    return new Response('', { status: 403 });
  });
  await assert.rejects(client.lists(), /Actualiza MERCACOUNT_TOKEN/);
  assert.equal(calls, 1);
});

const jwt = claims => 'header.' + Buffer.from(JSON.stringify(claims)).toString('base64url') + '.signature';

test('lee y actualiza el carrito con el identificador del token de Mercadona', async () => {
  for (const claims of [{ customer_id: 'abc-123' }, { customer_uuid: 'abc-123' }]) {
    const token = jwt(claims);
    const methods = [];
    const shop = mercadona({ MERCADONA_TOKEN: 'Bearer ' + token }, async (url, opts) => {
      assert.equal(url, cartUrl);
      assert.equal(opts.headers.Authorization, 'Bearer ' + token);
      methods.push(opts.method);
      return Response.json(fixture().cart);
    });
    await shop.cart();
    await shop.update({ id: 'my-cart', version: 3, lines: [{ product_id: '12', quantity: 1, sources: [] }] });
    assert.deepEqual(methods, ['GET', 'PUT']);
  }
});

test('pide el identificador de cliente si el token no proporciona una ruta válida', async () => {
  for (const token of ['opaque', jwt({}), jwt({ customer_id: '../other' })]) {
    await assert.rejects(mercadona({ MERCADONA_TOKEN: token }, async () => assert.fail()).cart(), /MERCADONA_CUSTOMER_ID/);
  }
});

test('no sigue dominios arbitrarios ni confunde permisos con caducidad ni expone errores privados', async () => {
  assert.throws(() => mercacount({ MERCACOUNT_ORIGIN: 'https://api.mercacount.app.example.org' }));
  assert.throws(() => mercacount({ MERCACOUNT_ORIGIN: 'https://api.mercacount.com' }));
  let calls = 0;
  const config = {
    MERCACOUNT_TOKEN: jwt({ exp: Math.floor(Date.now() / 1000) + 3600 }),
    MERCACOUNT_REFRESH_TOKEN: 'r', MERCACOUNT_ORIGIN: 'http://localhost:8080',
  };
  const client = mercacount(config, async url => {
    assert.equal(url, 'http://localhost:8080/api/lists');
    calls++;
    return new Response('secreto', { status: 403 });
  });
  await assert.rejects(client.lists(), error => /403/.test(error.message) && !error.message.includes('secreto'));
  assert.equal(calls, 1);
});

test('informa de referencias no exportables y nunca reduce cantidades ni escribe sin cambios', async () => {
  const f = fixture();
  f.items.push(item(5, '99', 1), item(6, '8', 2), item(7, '../', 3), item(8, '4', 1));
  f.cart.lines.push(line('4', 5));
  f.products.set('12', null);
  f.products.set('23.2', { ...product('23.2'), price_instructions: { selling_method: 1 } });
  f.products.set('99', { ...product('99'), display_name: 'Otro' });
  f.products.set('8', { ...product('8'), limit: 1 });
  const result = await f.exporter.preview(9);
  assert.equal(result.skipped.length, 5);
  assert.equal(result.covered[0].current, 5);
  assert.equal(result.previewId, null);
  assert.equal(f.writes.length, 0);
});

for (const [name, change] of Object.entries({
  lista: f => f.items[0].quantity++,
  versión: f => f.cart.version++,
  cantidad: f => f.cart.lines[0].quantity++,
  disponibilidad: f => f.products.set('12', null),
  pedido: f => f.cart.open_order_id = 99,
  duplicados: f => f.cart.lines.push(line('12', 4)),
  formato: f => delete f.cart.lines[1].product,
})) {
  test('bloquea cambios antes de confirmar en ' + name, async () => {
    const f = fixture();
    const { previewId } = await f.exporter.preview(9);
    change(f);
    await assert.rejects(f.exporter.confirm(previewId));
    assert.equal(f.writes.length, 0);
  });
}

test('la propuesta caduca y no se permiten dos escrituras simultáneas', async () => {
  const f = fixture();
  let time = 0;
  const exporter = transfer(f.source, f.shop, () => time);
  const first = await exporter.preview(9);
  time += 300_000;
  await assert.rejects(exporter.confirm(first.previewId), /caducada/);
  const { previewId } = await exporter.preview(9);
  const send = exporter.confirm(previewId);
  await assert.rejects(exporter.confirm(previewId), /en curso/);
  await send;
  assert.equal(f.writes.length, 1);
});

for (const failure of ['fail', 'ignore']) {
  test('no reintenta un envío sin verificar (' + failure + ')', async () => {
    const f = fixture();
    f[failure] = true;
    const { previewId } = await f.exporter.preview(9);
    await assert.rejects(f.exporter.confirm(previewId), error =>
      /antes de repetir/.test(error.message) && !error.message.includes('secreto'));
    await assert.rejects(f.exporter.confirm(previewId), /utilizada/);
    assert.equal(f.writes.length, 1);
  });
}

test('exportación parcial conserva lo que ya hay y devuelve las omisiones al confirmar', async () => {
  const f = fixture();
  f.products.set('12', null);
  const preview = await f.exporter.preview(9);
  assert.deepEqual(preview.skipped.map(item => item.externalId), ['12']);
  const result = await f.exporter.confirm(preview.previewId);
  assert.deepEqual(result.skipped, preview.skipped);
  assert.deepEqual(result.cart.lines.map(item => [item.externalId, item.quantity]),
    [['12', 1], ['47', 0.5], ['23.2', 4]]);
});

test('una lista sin artículos activos no envía cambios ni necesita sesión de tienda', async () => {
  const f = fixture();
  f.items = [item(5, '20', 1, 'scheduled')];
  const exporter = transfer(f.source, mercadona({}));
  await assert.rejects(exporter.preview(9), /no tiene artículos activos/);
});

test('detecta ediciones en el carrito durante la comprobación de las fichas', async () => {
  const f = fixture();
  const { previewId } = await f.exporter.preview(9);
  const product = f.shop.product;
  f.shop.product = async id => {
    f.cart.version++;
    return product(id);
  };
  await assert.rejects(f.exporter.confirm(previewId), /Cambió/);
  assert.equal(f.writes.length, 0);
});

test('comprueba exp antes de cada consulta y renueva solo cuando quedan menos de 60 segundos', async t => {
  let now = 1_800_000_000_000;
  t.mock.method(Date, 'now', () => now);
  const token = jwt({ exp: now / 1000 + 60 });
  const config = { MERCACOUNT_TOKEN: ' Bearer ' + token + ' ', MERCACOUNT_REFRESH_TOKEN: 'r' };
  const calls = [];
  const client = mercacount(config, async (url, { method, headers }) => {
    calls.push([method, url, headers.Authorization]);
    return method === 'POST' ? Response.json({ token: 'nuevo', refreshToken: 's' }) : Response.json([]);
  });
  await client.lists();
  now += 1000;
  await client.items(9);
  assert.deepEqual(calls, [
    ['GET', lists, 'Bearer ' + token],
    ['POST', 'https://api.mercacount.app/api/auth/refresh', undefined],
    ['GET', lists + '/9/items', 'Bearer nuevo'],
  ]);
});

test('sin exp numérico espera al rechazo de la API para renovar', async () => {
  for (const token of ['a.b.c', jwt({}), jwt({ exp: '0' })]) {
    const calls = [];
    const client = mercacount({ MERCACOUNT_TOKEN: token, MERCACOUNT_REFRESH_TOKEN: 'r' }, async (_, { method }) => {
      calls.push(method);
      if (method === 'POST') return Response.json({ token: 'nuevo', refreshToken: 's' });
      return calls.length === 1 ? new Response('', { status: 403 }) : Response.json([]);
    });
    await client.lists();
    assert.deepEqual(calls, ['GET', 'POST', 'GET']);
  }
});

test('con el JWT caducado renueva antes de leer, una sola vez en paralelo y persiste el par', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'mc-session-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const file = join(dir, '.env.session');
  const config = { MERCACOUNT_TOKEN: jwt({ exp: 1 }), MERCACOUNT_REFRESH_TOKEN: 'r0' };
  const rotations = [];
  const reads = [];
  let valid = jwt({ exp: Math.floor(Date.now() / 1000) + 3600 });
  async function mock(url, { method, headers, body }) {
    if (method === 'POST') {
      assert.equal(url, 'https://api.mercacount.app/api/auth/refresh');
      assert.equal(headers.Authorization, undefined);
      rotations.push(JSON.parse(body));
      return Response.json({ token: valid, refreshToken: 'r' + rotations.length, email: 'privado' });
    }
    assert.equal(url, lists);
    assert.equal(method, 'GET');
    reads.push(headers.Authorization);
    if (headers.Authorization !== 'Bearer ' + valid) return new Response('', { status: 403 });
    return Response.json([{ id: 1, name: 'Casa' }]);
  }
  const start = () => mercacount(config, mock, sessionStore(config, file));
  const client = start();
  await Promise.all([client.lists(), client.lists(), client.lists()]);
  assert.deepEqual(reads, Array(3).fill('Bearer ' + valid));
  assert.deepEqual(rotations, [{ refreshToken: 'r0' }]);
  assert.equal(statSync(file).mode & 0o777, 0o600);
  assert.ok(!readFileSync(file, 'utf8').includes('privado'));
  const restarted = start();
  assert.equal((await restarted.lists())[0].name, 'Casa');
  assert.equal(rotations.length, 1);
  valid = 't2';
  await restarted.lists();
  await client.lists();
  assert.deepEqual(rotations, [{ refreshToken: 'r0' }, { refreshToken: 'r1' }]);
  assert.equal(sessionStore({ ...config, MERCACOUNT_REFRESH_TOKEN: 'otra' }, file).read(), undefined);
});

test('la renovación rechazada no expone secretos, no guarda el fallo y libera el bloqueo', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'mc-session-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const file = join(dir, '.env.session');
  const config = { MERCACOUNT_TOKEN: jwt({ exp: 0 }), MERCACOUNT_REFRESH_TOKEN: 'r' };
  const store = sessionStore(config, file);
  const mock = async (_, { method }) => {
    assert.equal(method, 'POST');
    return new Response('secreto', { status: 401 });
  };
  const client = mercacount(config, mock, store);
  await assert.rejects(client.lists(), err => /Renovación rechazada/.test(err.message) && !err.message.includes('secreto'));
  assert.equal(store.read(), undefined);
  assert.throws(() => statSync(file + '.lock'), { code: 'ENOENT' });
});

test('si la lectura sigue fallando tras renovar, no vuelve a rotar', async () => {
  for (const token of ['a', undefined, jwt({ exp: 1 })]) {
    const methods = [];
    const client = mercacount({ MERCACOUNT_TOKEN: token, MERCACOUNT_REFRESH_TOKEN: 'r' }, async (_, { method }) => {
      methods.push(method);
      return method === 'POST' ? Response.json({ token: 'b', refreshToken: 's' }) : new Response('', { status: 401 });
    });
    await assert.rejects(client.lists(), /401/);
    assert.deepEqual(methods, token === 'a' ? ['GET', 'POST', 'GET'] : ['POST', 'GET']);
  }
});

test('Mercadona renueva antes de caducar y nunca reenvía un PUT rechazado', async () => {
  const methods = [];
  const shop = mercadona({
    ...env, MERCADONA_TOKEN: jwt({ exp: Math.floor(Date.now() / 1000) + 10 }), MERCADONA_REFRESH_TOKEN: 'r',
  }, async (_, { method, headers }) => {
    methods.push(method);
    if (method === 'POST') return Response.json({ access_token: 'nuevo', refresh_token: 's' });
    assert.equal(headers.Authorization, 'Bearer nuevo');
    if (method === 'GET') return Response.json(fixture().cart);
    return new Response('', { status: 401 });
  });
  await shop.cart();
  await assert.rejects(shop.update({ lines: [{ product_id: '12', quantity: 1 }] }), /401/);
  assert.deepEqual(methods, ['POST', 'GET', 'PUT']);
});

test('renueva el token de Mercadona con refresh_token y reutiliza el par rotado', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'md-session-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const file = join(dir, '.mercadona.session');
  const config = { MERCADONA_REFRESH_TOKEN: 'r0' };
  const rotations = [];
  let valid = 'a1';
  const mock = async (url, { method, headers, body }) => {
    if (method === 'POST') {
      assert.equal(url, 'https://tienda.mercadona.es/api/auth/tokens/');
      assert.equal(headers.Authorization, undefined);
      rotations.push(JSON.parse(body));
      return Response.json({ access_token: valid, refresh_token: 'r' + rotations.length, customer_id: 'abc-123' });
    }
    assert.equal(url, cartUrl);
    if (headers.Authorization !== 'Bearer ' + valid) return new Response('', { status: 401 });
    return Response.json(fixture().cart);
  };
  const start = () => mercadona({ ...config }, mock, sessionStore({ ...config }, file, 'MERCADONA'));
  assert.equal((await start().cart()).lines.length, 2);
  assert.deepEqual(rotations, [{ refresh_token: 'r0' }]);
  assert.equal(statSync(file).mode & 0o777, 0o600);
  const restarted = start();
  await restarted.cart();
  assert.equal(rotations.length, 1);
  valid = 'a2';
  await restarted.cart();
  assert.deepEqual(rotations, [{ refresh_token: 'r0' }, { refresh_token: 'r1' }]);
});

test('la renovación de Mercadona rechazada no expone secretos', async () => {
  const shop = mercadona({ MERCADONA_REFRESH_TOKEN: 'r' }, async () => new Response('secreto', { status: 401 }));
  await assert.rejects(shop.cart(), error =>
    /Renovación de Mercadona/.test(error.message) && !error.message.includes('secreto'));
});

test('exportación local por nombre exacto sin distinguir mayúsculas, cancelación y confirmación', async () => {
  const f = fixture();
  f.source.lists = async () => [{ id: 8, name: 'Familia extra' }, { id: 9, name: 'Familia' }];
  const output = [];
  const run = answer => exportList('familia', f, async () => answer, line => output.push(line));
  await run(false);
  assert.equal(f.writes.length, 0);
  await run(true);
  assert.equal(f.writes.length, 1);
  assert.match(output.at(-1), /Carrito verificado/);
});

test('la exportación local se detiene si falta la lista o si hay homónimos', async () => {
  const f = fixture();
  await assert.rejects(exportList('Familia', f), /No se encontró/);
  f.source.lists = async () => [{ id: 1, name: 'Familia' }, { id: 2, name: 'familia' }];
  await assert.rejects(exportList('Familia', f), /varias listas/);
  assert.equal(f.writes.length, 0);
});

test('programados solo bajo petición, sin alterar los artículos de exportación', async () => {
  const product = { id: 8, externalId: '23', name: 'Arroz', packaging: 'Caja' };
  const active = { id: 1, product, quantity: 1, kind: 'once', state: 'active' };
  const scheduled = { ...active, id: 2, kind: 'recurring', state: 'scheduled', recurrence: { every: 2, unit: 'week' } };
  const source = mercacount(env, async () => Response.json([active, scheduled]));
  assert.deepEqual(await source.items(1), [{ itemId: 1, externalId: '23', name: 'Arroz', packaging: 'Caja', quantity: 1 }]);
  assert.equal((await source.items(1, false)).length, 1);
  const items = await source.items(1, true);
  assert.equal(items[1].productId, 8);
  assert.equal(items[1].state, 'scheduled');
  assert.deepEqual(items[1].recurrence, scheduled.recurrence);
});

test('la búsqueda de ingredientes agrupa consultas y limita las páginas', async t => {
  const calls = [];
  const source = { search: async (q, page, size, store, listId) => { calls.push([q, page, size, store, listId]); return { items: [] }; } };
  const server = createServer({ source });
  const client = new Client({ name: 'test', version: '1' });
  const [a, b] = InMemoryTransport.createLinkedPair();
  await Promise.all([client.connect(a), server.connect(b)]);
  t.after(() => client.close());
  const call = args => client.callTool({ name: 'mercacount_buscar_productos', arguments: args });
  const response = await call({ listId: 7, store: 'both', q: ['Tomate', 'tomate ', 'Pasta'] });
  assert.equal(response.structuredContent.results.length, 2);
  assert.deepEqual(calls, [['tomate', 0, 10, 'both', 7], ['pasta', 0, 10, 'both', 7]]);
  assert.ok((await call({ q: 'tomate', size: 21 })).isError);
  assert.equal(calls.length, 2);
  for (const store of ['dia', 'carrefour', 'carrefour,dia', 'mercadona,lidl,carrefour,dia']) {
    await call({ listId: 7, store, q: 'arroz' });
    assert.deepEqual(calls.at(-1), ['arroz', 0, 10, store, 7]);
  }
});

test('la lista mixta muestra ambas tiendas y solo exporta Mercadona aunque coincida la referencia', async () => {
  const rows = ['mercadona', 'lidl'].map((store, i) => ({
    ...item(i + 1, '23', 1), product: { externalId: '23', name: 'Arroz', store },
  }));
  const source = mercacount(env, async () => Response.json(rows));
  assert.deepEqual((await source.items(1, false)).map(i => i.store), ['mercadona', 'lidl']);
  assert.deepEqual((await source.items(1)).map(i => i.itemId), [1]);
});
