import { createHash, createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { WebStandardStreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/webStandardStreamableHttp.js';
import { createServer } from '../mcp.mjs';
import { UserError } from '../clients.mjs';
import { accounts, link } from './accounts.mjs';
import { vault } from './vault.mjs';

const hex = /^[a-f0-9]{64}$/;
const personal = /^mc_[a-f0-9]{64}$/;
const profileKey = /^mc_([a-f0-9]{64})_[a-f0-9]{64}$/;
const profileRoute = /^\/profiles\/([1-9]\d{0,18})(\/(?:key|mercacount|mercadona))?$/;
const providerPath = /^\/account\/(mercacount|mercadona)$/;
const json = (body, status = 200) => Response.json(body, { status });
const failure = (status, error) => json({ error }, status);
const unauthorized = () => new Response(null, { status: 401, headers: { 'WWW-Authenticate': 'Bearer' } });
const hash = key => createHash('sha256').update(key).digest('hex');

async function route(request, env) {
  const url = new URL(request.url);
  const path = url.pathname;
  if (url.protocol !== 'https:' && !['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname)) {
    return failure(403, 'Se requiere HTTPS.');
  }
  if (url.search || request.headers.has('Origin')) return failure(403, 'Origen no admitido.');
  if (!hex.test(env.ADMIN_KEY) || !hex.test(env.ENCRYPTION_KEY) || env.ADMIN_KEY === env.ENCRYPTION_KEY) {
    return failure(503, 'Revisa la configuración del Worker.');
  }
  const key = /^Bearer (\S+)$/i.exec(request.headers.get('Authorization'))?.[1];
  const method = request.method;
  const create = path === '/admin/users' && method === 'POST';
  const revoke = method === 'DELETE' && /^\/admin\/users\/([a-f0-9]{64})$/.exec(path);
  const account = id => env.ACCOUNTS.get(env.ACCOUNTS.idFromName(id));
  // Solo Spring conoce PROFILE_KEY. El identificador procede de su Principal.
  const profile = profileRoute.exec(path);
  if (profile) {
    if (!hex.test(env.PROFILE_KEY) || !hex.test(key) ||
        !timingSafeEqual(Buffer.from(key), Buffer.from(env.PROFILE_KEY))) return unauthorized();
    const owner = createHmac('sha256', env.ENCRYPTION_KEY).update('profile/' + profile[1]).digest('hex');
    const headers = { 'X-Owner': owner, 'Content-Type': request.headers.get('Content-Type') || '' };
    return account('profile/' + owner).fetch('https://internal/profile' + (profile[2] || ''), {
      method, headers, body: request.body,
    });
  }
  if (create || revoke) {
    if (!hex.test(key) || !timingSafeEqual(Buffer.from(key), Buffer.from(env.ADMIN_KEY))) return unauthorized();
    if (revoke) return account(revoke[1]).fetch('https://internal/revoke', { method });
    const apiKey = 'mc_' + randomBytes(32).toString('hex');
    const id = hash(apiKey);
    const result = await account(id).fetch('https://internal/create', { method });
    if (!result.ok) return failure(503, 'No se pudo crear la clave.');
    return json({ id, apiKey }, 201);
  }
  const owner = profileKey.exec(key)?.[1];
  if (!personal.test(key) && !(owner && path === '/mcp')) return unauthorized();
  if (path === '/mcp') {
    if (method !== 'POST') return new Response(null, { status: 405, headers: { Allow: 'POST' } });
  } else if (!(path === '/account' && method === 'GET') &&
      !(providerPath.test(path) && ['PUT', 'DELETE'].includes(method))) {
    return failure(404, 'Ruta desconocida.');
  }
  // El objeto se elige exclusivamente con el hash de la clave. Nunca se reenvía
  // la cabecera de autorización ni se permite invocar las rutas internas.
  const headers = new Headers();
  for (const field of ['Accept', 'Content-Type', 'MCP-Protocol-Version']) {
    if (request.headers.has(field)) headers.set(field, request.headers.get(field));
  }
  if (owner) headers.set('X-Key-Hash', hash(key));
  return account(owner ? 'profile/' + owner : hash(key)).fetch('https://internal' + path, { method, headers, body: request.body });
}

export default {
  async fetch(request, env) {
    try {
      const result = await route(request, env);
      const response = new Response(result.body, result);
      response.headers.set('Cache-Control', 'no-store');
      return response;
    } catch {
      return failure(500, 'No se pudo completar la operación.');
    }
  },
};

async function bodyOf(request, { optional = false } = {}) {
  const isJson = request.headers.get('content-type')?.split(';')[0].trim() === 'application/json';
  if (!isJson && !optional) throw new UserError('Se requiere JSON.');
  const decoder = new TextDecoder();
  let text = '', size = 0;
  for await (const part of request.body ?? []) {
    size += part.byteLength;
    if (!isJson && size > 0) throw new UserError('Se requiere JSON.');
    if (size > 65536) throw new UserError('Solicitud demasiado grande.');
    text += decoder.decode(part, { stream: true });
  }
  if (optional && size === 0) return;
  try {
    const data = JSON.parse(text + decoder.decode());
    if (data && typeof data === 'object' && !Array.isArray(data)) return data;
  } catch { /* No devolver el contenido de la solicitud. */ }
  throw new UserError('Se requiere un objeto JSON.');
}

export class Account {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
    this.ready = Promise.resolve();
  }

  // Los fetch externos permiten intercalar eventos en un Durable Object.
  // Serializar por usuario incluye rotaciones, desvinculaciones y confirmaciones.
  fetch(request) {
    const result = this.ready.then(() => this.handle(request)).catch(error =>
      error instanceof UserError ? failure(400, error.message) : failure(500, 'Error al procesar la cuenta.'));
    this.ready = result.then(() => undefined);
    return result;
  }

  async profile(request, path) {
    const storage = this.ctx.storage;
    const store = await vault(this.ctx, this.env.ENCRYPTION_KEY);
    const current = await storage.get('credential');
    const status = async (credential, apiKey) => json({
      active: !!credential, suffix: credential?.suffix, apiKey,
      mercacount: !!await storage.get('mercacount'),
      mercadona: !!await storage.get('mercadona'),
    });
    const method = request.method;
    if (path === '/profile' && method === 'GET') return status(current);
    if (path === '/profile' && method === 'DELETE') {
      await storage.delete(['credential', 'mercacount', 'mercadona', 'preview']);
      return status(null);
    }
    if (path === '/profile/key' && method === 'DELETE') {
      await storage.delete(['credential', 'preview']);
      return status(null);
    }
    if (path === '/profile/key' && method === 'POST') {
      if (current) return failure(409, 'Ya hay una clave activa.');
      if (await storage.get('mercacount')) {
        const body = await bodyOf(request, { optional: true });
        if (body) return failure(409, 'Ya hay una sesión de MercaCount vinculada. Envía la solicitud sin cuerpo.');
      } else {
        // Si falla la vinculación inicial no se emite la clave.
        await link('mercacount', await bodyOf(request), store, fetch.bind(globalThis));
      }
      const apiKey = 'mc_' + request.headers.get('X-Owner') + '_' + randomBytes(32).toString('hex');
      const credential = { digest: hash(apiKey), suffix: apiKey.slice(-6) };
      await storage.put('credential', credential);
      return status(credential, apiKey);
    }
    const provider = /^\/profile\/(mercacount|mercadona)$/.exec(path)?.[1];
    if (!provider || !['PUT', 'DELETE'].includes(method)) return failure(405, 'Operación no admitida.');
    if (method === 'DELETE') await storage.delete([provider, 'preview']);
    else await link(provider, await bodyOf(request), store, fetch.bind(globalThis));
    return status(current);
  }

  async handle(request) {
    const { pathname } = new URL(request.url);
    const storage = this.ctx.storage;
    if (pathname === '/create') {
      await storage.put('active', true);
      return json({ active: true });
    }
    if (pathname === '/revoke') {
      await storage.deleteAll();
      return json({ active: false });
    }
    if (pathname.startsWith('/profile')) return this.profile(request, pathname);
    const digest = request.headers.get('X-Key-Hash');
    if (digest) {
      // Comprobar dentro de la cola, también si se revocó mientras esperaba.
      const credential = await storage.get('credential');
      if (!credential || !timingSafeEqual(Buffer.from(digest), Buffer.from(credential.digest))) return unauthorized();
    } else if (!await storage.get('active')) return unauthorized();
    const store = await vault(this.ctx, this.env.ENCRYPTION_KEY);
    if (pathname === '/account') {
      return json({ mercacount: !!await store.get('mercacount'), mercadona: !!await store.get('mercadona') });
    }
    const provider = providerPath.exec(pathname)?.[1];
    if (provider) {
      if (request.method === 'DELETE') {
        await storage.delete([provider, 'preview']);
        return json({ linked: false });
      }
      await link(provider, await bodyOf(request), store, fetch.bind(globalThis));
      return json({ linked: true });
    }
    const parsedBody = await bodyOf(request);
    const server = createServer(await accounts(store, fetch.bind(globalThis)));
    const transport = new WebStandardStreamableHTTPServerTransport({
      sessionIdGenerator: undefined, enableJsonResponse: true,
    });
    try {
      await server.connect(transport);
      return await transport.handleRequest(request, { parsedBody });
    } finally {
      await server.close();
    }
  }
}
