import { Miniflare, convertV4MiniflareOptions } from 'miniflare';
import { build } from 'esbuild';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import { once } from 'node:events';

const env = process.env,
  web = 'https://www.mercacount.app',
  resource = web + '/mcp',
  api = 'http://127.0.0.1:18952';
async function main() {
  assert.equal(env.MCP_WORKER_URL, 'http://127.0.0.1:18953');
  const wrangler = JSON.parse(readFileSync('worker/wrangler.jsonc', 'utf8'));
  const out = await build({
    entryPoints: ['worker/index.mjs'],
    bundle: true,
    format: 'esm',
    platform: 'browser',
    external: ['node:*'],
    write: false,
  });
  const mf = new Miniflare(
    convertV4MiniflareOptions({
      modules: true,
      script: out.outputFiles[0].text,
      cf: false,
      host: '127.0.0.1',
      port: 0,
      compatibilityDate: wrangler.compatibility_date,
      compatibilityFlags: wrangler.compatibility_flags,
      bindings: {
        ADMIN_KEY: 'a'.repeat(64),
        ENCRYPTION_KEY: 'b'.repeat(64),
        PROFILE_KEY: env.MCP_PROFILE_KEY,
        OAUTH_ENABLED: 'true', LIST_WRITE_ENABLED: 'true',
        MCP_INTROSPECTION_SECRET: env.MCP_INTROSPECTION_SECRET,
      },
      durableObjects: { ACCOUNTS: { className: 'Account', useSQLite: true } },
      outboundService: async (r) => {
        const url = new URL(r.url);
        assert.equal(url.hostname, 'api.mercacount.app');
        const res = await fetch(api + url.pathname + url.search, {
          method: r.method,
          headers: Object.fromEntries(r.headers),
          body: r.method === 'POST' ? await r.text() : undefined,
        });
        if (url.pathname === '/api/auth/refresh') {
          const session = await res.clone().json();
          assert.equal(session.refreshExpiresInMs, 90 * 86400000);
          const claims = JSON.parse(Buffer.from(session.refreshToken.split('.')[1], 'base64url'));
          assert.equal(claims.exp - claims.iat, 90 * 86400);
        }
        console.log('worker ->', url.pathname, res.status);
        return new Response(await res.arrayBuffer(), { status: res.status, headers: res.headers });
      },
    }),
  );
  const bridge = createServer(async (req, res) => {
    const data = [];
    for await (const chunk of req) data.push(chunk);
    const headers = { authorization: req.headers.authorization };
    for (const name of ['if-none-match', 'content-type'])
      if (req.headers[name]) headers[name] = req.headers[name];
    const response = await mf.dispatchFetch('https://worker.test' + req.url, {
      method: req.method,
      headers,
      body: data.length ? Buffer.concat(data) : undefined,
    });

    res.writeHead(response.status, { 'content-type': 'application/json' });
    res.end(Buffer.from(await response.arrayBuffer()));
  });
  try {
    await mf.ready;
    bridge.listen(18953, '127.0.0.1');
    await once(bridge, 'listening');
    const req = async (path, opt = {}) => {
      const r = await fetch(api + path, { redirect: 'manual', ...opt });
      console.log(opt.method || 'GET', path.split('?')[0].replace(/consent\/.*/, 'consent'), r.status);
      assert(r.ok || r.status === 302);
      return r;
    };
    const post = (body, h = {}) => ({
      method: 'POST',
      headers: { 'Content-Type': 'application/json', ...h },
      body: JSON.stringify(body),
    });
    const { token } = await (
      await req('/api/auth/login', post({ email: 'pilot@example.test', password: 'Testing-1abc' }))
    ).json();
    const headers = { Authorization: 'Bearer ' + token };
    const initial = await mf.dispatchFetch(resource, post({ jsonrpc: '2.0', id: 1, method: 'initialize' }));
    assert.equal(initial.status, 401);
    const scope = /scope="([^"]+)"/.exec(initial.headers.get('www-authenticate'))[1];
    assert.equal(scope, 'lists:read lists:write');
    const tokens = [];
    for (const c of JSON.parse(env.MCP_OAUTH_CLIENTS)) {
      const verifier = crypto.randomBytes(40).toString('base64url');
      const params = new URLSearchParams({
        response_type: 'code',
        client_id: c.id,
        redirect_uri: c.redirectUri,
        scope,
        state: 'test+&%',
        resource,
        code_challenge: crypto.createHash('sha256').update(verifier).digest('base64url'),
        code_challenge_method: 'S256',
      });
      const r = await req('/oauth2/authorize?' + params);
      const cookie = r.headers.get('set-cookie').split(';')[0];
      const path = '/api/me/mcp/consent/' + r.headers.get('location').split('/').pop();
      const h = { ...headers, cookie, Origin: web };
      const consent = await (await req(path, { headers: h })).json();
      assert.deepEqual(consent.scopes.sort(), ['lists:read', 'lists:write']);
      const { redirectUrl } = await (
        await req(path, post({ approved: true, scopes: consent.scopes }, h))
      ).json();
      const cb = new URL(redirectUrl);
      assert.equal(cb.origin + cb.pathname, c.redirectUri);
      assert.equal(cb.searchParams.get('state'), 'test+&%');
      const result = await (
        await req('/oauth2/token', {
          method: 'POST',
          body: new URLSearchParams({
            client_id: c.id,
            grant_type: 'authorization_code',
            code: cb.searchParams.get('code'),
            redirect_uri: c.redirectUri,
            resource,
            code_verifier: verifier,
          }),
        })
      ).json();
      assert.ok(result.refresh_token);
      const renewed = await (await req('/oauth2/token', {
        method: 'POST',
        body: new URLSearchParams({ client_id: c.id, grant_type: 'refresh_token', resource, refresh_token: result.refresh_token }),
      })).json();
      assert.ok(renewed.refresh_token && renewed.refresh_token !== result.refresh_token);
      tokens.push(renewed.access_token);
    }
    const profile = await (await req('/api/me/mcp', { headers })).json();
    assert.equal(profile.active, false);
    assert.equal(profile.mercacount, true);
    assert.equal(profile.applications.length, 2);
    const key = (await (await req('/api/me/mcp/key', post({}, headers))).json()).apiKey;
    async function rpc(token, expected = 200, name = 'mercacount_listas', args = {}, error = false) {
      const r = await mf.dispatchFetch(
        resource,
        post(
          { jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name, arguments: args } },
          { Authorization: 'Bearer ' + token, Accept: 'application/json, text/event-stream' },
        ),
      );
      console.log('rpc', name, r.status);
      assert.equal(r.status, expected);
      if (expected === 200) {
        const body = await r.json();
        assert.equal(!!body.result?.isError, error, body.result?.isError ? body.result.content[0].text : name);
        return body.result.structuredContent;
      }
    }
    await rpc(tokens[0]);
    await rpc(tokens[1]);
    await rpc(key);
    await rpc(tokens[0], 200, 'mercadona_carrito', {}, true);
    const prepare = (args, error) => rpc(tokens[0], 200, 'mercacount_preparar_cambios', args, error);
    const lookup = (proposalId, index = 0, error = false) =>
      rpc(tokens[index], 200, 'mercacount_estado_cambios', { proposalId }, error);
    const catalog = await rpc(tokens[0], 200, 'mercacount_buscar_productos', { q: 'tomate' });
    assert.equal(catalog.items[0].productId, 2);
    const recipe = { listId: 1, operationId: 'recipe', skipped: ['Aceite en casa'], changes: [
      { op: 'ensure', productId: 1, quantity: 1, recipeAmount: '750 ml' },
      { op: 'ensure', productId: 2, quantity: 2, recipeAmount: '600 g' },
      { op: 'ensure', productId: 3, quantity: 1, recipeAmount: '12 placas' },
    ] };
    const plan = await prepare(recipe);
    const applied = result => {
      assert.equal(result.status, 'applied');
      assert.ok(!('reviewUrl' in result));
      assert.ok(!('expiresAt' in result));
    };
    applied(plan);
    assert.equal(plan.covered.length, 1);
    assert.equal(plan.additionalCents, 270);
    assert.equal(plan.changes.length, 2);
    assert.deepEqual(plan.changes.map(line => line.participantCount), [2, 2]);
    assert.equal((await prepare(recipe)).proposalId, plan.proposalId);
    await prepare({ ...recipe, skipped: [] }, true);
    await lookup(plan.proposalId, 1, true);
    const path = '/api/me/mcp/list-proposals/' + plan.proposalId;
    const second = await (await req('/api/auth/login', post({ email: 'other@example.test', password: 'Testing-1abc' }))).json();
    assert.equal((await fetch(api + path, { headers: { Authorization: 'Bearer ' + second.token } })).status, 404);
    const decide = async (id, approved = true) => (await req('/api/me/mcp/list-proposals/' + id, post({ approved }, headers))).json();
    applied(await lookup(plan.proposalId));
    assert.equal((await prepare({ ...recipe, operationId: 'again' })).status, 'covered');
    const readItems = async () => (await rpc(tokens[0], 200, 'mercacount_articulos', { listId: 1 })).items;
    const lines = await readItems();
    assert.equal(lines.length, 3);
    const pasta = lines.find(i => i.productId === 3);
    const change = { listId: 1, operationId: 'edit', changes: [
      { op: 'set', itemId: 2, quantity: 3 }, { op: 'remove', itemId: pasta.itemId },
    ] };
    const edit = await prepare(change);
    assert.equal(edit.status, 'pending');
    assert.ok(edit.reviewUrl.endsWith('/' + edit.proposalId));
    assert.equal((await readItems()).length, 3);
    const stale = await prepare({ ...change, operationId: 'stale' });
    const results = await Promise.all([decide(edit.proposalId), decide(edit.proposalId)]);
    assert(results.every(p => p.status === 'applied'));
    assert.equal((await decide(stale.proposalId)).status, 'conflict');
    assert.equal((await readItems()).length, 2);
    const add = { listId: 1, operationId: 'private', changes: [{ op: 'add', productId: 1, quantity: 2, onlyMe: true }] };
    const set = { listId: 1, operationId: 'quantity', changes: [{ op: 'set', itemId: 1, quantity: 2 }] };
    assert.equal((await decide((await prepare(set)).proposalId, false)).status, 'cancelled');
    const personal = await prepare(add);
    assert.equal(personal.changes[0].participantCount, 1);
    assert.equal(personal.changes[0].current, 0);
    applied(personal);
    applied(await prepare(add));
    const milk = (await (await req('/api/lists/1/items', { headers })).json()).filter(i => i.product.id === 1);
    assert.equal(milk.length, 2);
    assert.deepEqual(milk.find(i => i.quantity === 2).participantIds, [1]);
    assert.deepEqual(milk.find(i => i.quantity === 1).participantIds.sort(), [1,2]);
    const remove = { listId: 1, operationId: 'remove', changes: [
      { op: 'remove', itemId: milk.find(i => i.quantity === 2).id },
    ] };
    applied(await prepare(remove));
    applied(await prepare(remove));
    const remainingMilk = (await readItems()).filter(i => i.productId === 1);
    assert.equal(remainingMilk.length, 1);
    assert.equal(remainingMilk[0].quantity, 1);
    const pending = await prepare({ ...set, operationId: 'pending' });
    const first = profile.applications.find((a) => a.clientName === 'ChatGPT');
    await req('/api/me/mcp/applications/' + first.id, { method: 'DELETE', headers });
    assert.equal((await fetch(api + '/api/me/mcp/list-proposals/' + pending.proposalId, post({ approved: true }, headers))).status, 404);
    await rpc(tokens[0], 401);
    await rpc(tokens[1]);
    await rpc(key);
    const remaining = await rpc(tokens[1], 200, 'mercacount_preparar_cambios', set);
    await req('/api/lists/1/leave', post({}, headers));
    assert.equal((await fetch(api + '/api/me/mcp/list-proposals/' + remaining.proposalId, post({ approved: true }, headers))).status, 404);
    const afterLeave = await (await req('/api/lists/1/items', { headers: { Authorization: 'Bearer ' + second.token } })).json();
    assert.equal(afterLeave.find(i => i.id === 1).quantity, 1);
    console.log('OAuth MCP verificado con dos clientes simulados y clave personal.');
  } finally {
    bridge.close();
    await mf.dispose();
  }
}
await main();
