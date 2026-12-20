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
        OAUTH_ENABLED: 'true',
        MCP_INTROSPECTION_SECRET: env.MCP_INTROSPECTION_SECRET,
      },
      durableObjects: { ACCOUNTS: { className: 'Account', useSQLite: true } },
      outboundService: async (r) => {
        const url = new URL(r.url);
        assert.equal(url.hostname, 'api.mercacount.app');
        const res = await fetch(api + url.pathname, {
          method: r.method,
          headers: Object.fromEntries(r.headers),
          body: r.method === 'POST' ? await r.text() : undefined,
        });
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
    const tokens = [];
    for (const c of JSON.parse(env.MCP_OAUTH_CLIENTS)) {
      const verifier = crypto.randomBytes(40).toString('base64url');
      const params = new URLSearchParams({
        response_type: 'code',
        client_id: c.id,
        redirect_uri: c.redirectUri,
        scope: 'lists:read',
        state: 'test+&%',
        resource,
        code_challenge: crypto.createHash('sha256').update(verifier).digest('base64url'),
        code_challenge_method: 'S256',
      });
      const r = await req('/oauth2/authorize?' + params);
      const cookie = r.headers.get('set-cookie').split(';')[0];
      const path = '/api/me/mcp/consent/' + r.headers.get('location').split('/').pop();
      const h = { ...headers, cookie, Origin: web };
      await req(path, { headers: h });
      const { redirectUrl } = await (
        await req(path, post({ approved: true, scopes: ['lists:read'] }, h))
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
      tokens.push(result.access_token);
    }
    const profile = await (await req('/api/me/mcp', { headers })).json();
    assert.equal(profile.active, false);
    assert.equal(profile.mercacount, true);
    assert.equal(profile.applications.length, 2);
    const key = (await (await req('/api/me/mcp/key', post({}, headers))).json()).apiKey;
    async function rpc(token, expected = 200, name = 'mercacount_listas') {
      const r = await mf.dispatchFetch(
        resource,
        post(
          { jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name, arguments: {} } },
          { Authorization: 'Bearer ' + token, Accept: 'application/json, text/event-stream' },
        ),
      );
      console.log('rpc', name, r.status);
      assert.equal(r.status, expected);
      if (expected === 200) {
        const body = await r.json();
        assert(body.result && !body.result.isError);
      }
    }
    await rpc(tokens[0]);
    await rpc(tokens[1]);
    await rpc(key);
    await rpc(tokens[0], 403, 'mercadona_carrito');
    const first = profile.applications.find((a) => a.clientName === 'ChatGPT');
    await req('/api/me/mcp/applications/' + first.id, { method: 'DELETE', headers });
    await rpc(tokens[0], 401);
    await rpc(tokens[1]);
    await rpc(key);
    console.log('OAuth MCP verificado con dos clientes simulados y clave personal.');
  } finally {
    bridge.close();
    await mf.dispose();
  }
}
await main();
