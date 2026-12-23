import { createHash, createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { WebStandardStreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/webStandardStreamableHttp.js';
import { createServer } from '../mcp.mjs';
import { jwtClaims, UserError } from '../clients.mjs';
import { accounts, link } from './accounts.mjs';
import { consentChallenge, approvalTool, challenge, enabled, introspect, listWritable, metadata, metadataPath, permits, required, scopesForTool, writable } from './oauth.mjs';
import { clear, expire, proposals, review } from './proposals.mjs';
import { vault } from './vault.mjs';

const hex = /^[a-f0-9]{64}$/;
const personal = /^mc_[a-f0-9]{64}$/;
const profileKey = /^mc_([a-f0-9]{64})_[a-f0-9]{64}$/;
const profileRoute = /^\/profiles\/([1-9]\d{0,18})(\/(?:key|mercacount|renew-mercacount|mercadona|list-write|grants\/[\w-]{1,128}|proposals\/[0-9a-f-]{36}))?$/;
const providerPath = /^\/account\/(mercacount|mercadona)$/;
const json = (body, status = 200) => Response.json(body, { status });
const failure = (status, error) => json({ error }, status);
const unauthorized = () => new Response(null, { status: 401, headers: { 'WWW-Authenticate': 'Bearer' } });
const hash = key => createHash('sha256').update(key).digest('hex');

const ownerId = (env, id) => createHmac('sha256', env.ENCRYPTION_KEY).update('profile/' + id).digest('hex');

async function route(request, env) {
  const url = new URL(request.url);
  const path = url.pathname;
  if (url.protocol !== 'https:' && !['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname)) {
    return failure(403, 'Se requiere HTTPS.');
  }
  if (path === metadataPath && request.method === 'GET' && !url.search) return metadata(env);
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
    const owner = ownerId(env, profile[1]);
    const headers = { 'X-Owner': owner, 'Content-Type': request.headers.get('Content-Type') || '' };
    if (request.headers.get('If-None-Match') === '*') headers['If-None-Match'] = '*';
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
  let owner = profileKey.exec(key)?.[1];
  let auth;
  if (!personal.test(key) && !(owner && path === '/mcp')) {
    if (path !== '/mcp') return unauthorized();
    try {
      auth = await introspect(env, key);
    } catch {
      return failure(503, 'No se pudo verificar el acceso.');
    }
    if (!auth) return challenge(env);
    owner = ownerId(env, auth.user);
  }
  if (path === '/mcp') {
    if (method !== 'POST') return new Response(null, { status: 405, headers: { Allow: 'POST' } });
  } else if (!(path === '/account' && method === 'GET') &&
      !(providerPath.test(path) && ['PUT', 'DELETE'].includes(method))) {
    return failure(404, 'Ruta desconocida.');
  }
  // Nunca copiar cabeceras internas del cliente. El objeto recibe el token OAuth
  // para revalidar el permiso de escritura justo antes del envío.
  const headers = new Headers();
  for (const field of ['Accept', 'Content-Type', 'MCP-Protocol-Version']) {
    if (request.headers.has(field)) headers.set(field, request.headers.get(field));
  }
  if (auth) {
    headers.set('X-Grant', Buffer.from(JSON.stringify(auth)).toString('base64'));
    headers.set('X-Access', key);
  } else if (owner) headers.set('X-Key-Hash', hash(key));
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

  alarm() {
    const result = this.ready.then(async () => expire(this.ctx.storage, await vault(this.ctx, this.env.ENCRYPTION_KEY)));
    this.ready = result.catch(() => undefined);
    return result;
  }

  async profile(request, path) {
    const storage = this.ctx.storage;
    const store = await vault(this.ctx, this.env.ENCRYPTION_KEY);
    const current = await storage.get('credential');
    const status = async (credential, apiKey, renewMercaCount) => json({
      renewMercaCount,
      active: !!credential, suffix: credential?.suffix, apiKey,
      mercacount: !!await storage.get('mercacount'),
      mercadona: !!await storage.get('mercadona'),
    });
    const method = request.method;
    if (path === '/profile/list-write' && method === 'GET')
      return json({ enabled: listWritable(this.env) && !!await storage.get('mercacount') });
    if (path.startsWith('/profile/grants/') && method === 'DELETE') {
      await clear(storage, 'oauth-' + path.split('/').at(-1));
      return json({ ok: true });
    }
    if (path.startsWith('/profile/proposals/') && ['GET', 'POST'].includes(method)) {
      return review(storage, store, this.env, path.split('/').at(-1), method === 'POST' ? await bodyOf(request) : undefined);
    }
    // Migrar sesiones cortas al volver a autorizar. Solo Spring valida y emite la nueva sesión.
    const needsRenewal = async () => {
      const session = await store.get('mercacount');
      const exp = jwtClaims(session?.refreshToken || '')?.exp;
      return Number.isFinite(exp) && exp * 1000 < Date.now() + 89 * 86400000;
    };
    if (path === '/profile' && method === 'GET') {
      return status(current, undefined, await needsRenewal() || undefined);
    }
    if (path === '/profile/renew-mercacount' && method === 'PUT') {
      if (!await needsRenewal()) return failure(409, 'La sesión ya ha cambiado.');
      await link('mercacount', await bodyOf(request), store, fetch.bind(globalThis));
      return status(current);
    }
    if (path === '/profile' && method === 'DELETE') {
      await clear(storage);
      await storage.delete(['credential', 'mercacount', 'mercadona', 'preview']);
      return status(null);
    }
    if (path === '/profile/key' && method === 'DELETE') {
      await clear(storage, 'key');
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
    if (method === 'PUT' && request.headers.get('If-None-Match') === '*' && await storage.get(provider))
      return failure(409, 'Ya existe una sesión.');
    if (method === 'DELETE') {
      await clear(storage);
      await storage.delete([provider, 'preview']);
    } else await link(provider, await bodyOf(request), store, fetch.bind(globalThis));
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
    const grant = request.headers.get('X-Grant');
    const auth = grant && JSON.parse(Buffer.from(grant, 'base64').toString());
    if (auth) {
      if (auth.expires <= Date.now()) return challenge(this.env);
    } else if (digest) {
      // Comprobar dentro de la cola, también si se revocó mientras esperaba.
      const credential = await storage.get('credential');
      if (!credential || !timingSafeEqual(Buffer.from(digest), Buffer.from(credential.digest))) return challenge(this.env);
    } else if (!await storage.get('active')) return pathname === '/mcp' ? challenge(this.env) : unauthorized();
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
    const scopes = required(parsedBody);
    const offerLists = !!auth && listWritable(this.env);
    const cartCall = scopes?.includes('cart:read');
    const cartWrite = writable(this.env) && !!(digest || auth);
    if ((scopes?.includes('lists:write') && !offerLists) || (scopes?.includes('cart:write') && !cartWrite))
      return challenge(this.env, 403, scopes);

    // La autorización de la tienda solo se solicita al usarla y después de vincularla.
    let toolError;
    if (auth && cartCall && !await storage.get('mercadona')) {
      toolError = { isError: true, content: [{ type: 'text',
        text: 'Vincula Mercadona en Perfil → Integraciones → Servidor MCP y vuelve a intentarlo.' }] };
    } else if (auth && !permits(auth, scopes)) {
      if (!cartCall && !scopes.includes('lists:write')) return challenge(this.env, 403, scopes);
      toolError = consentChallenge(this.env, auth, scopes);
    }
    const canWrite = cartWrite && (!auth || auth.scopes.includes('cart:write'));
    const origin = auth ? 'oauth-' + auth.id : 'key';
    const verify = async () => {
      if (!auth) return;
      const next = await introspect(this.env, request.headers.get('X-Access')).catch(() => null);
      if (!next || next.id !== auth.id || next.client !== auth.client || next.user !== auth.user || !permits(next, scopes))
        throw new UserError('No se pudo revalidar la autorización.');
    };
    const services = await accounts(store, fetch.bind(globalThis));
    services.previews = proposals(storage, store, origin, auth?.label ?? 'Clave personal', canWrite, verify);
    const server = createServer(services, {
      listChanges: offerLists ? async input => {
        if (!await storage.get('mercacount')) throw new UserError('Vincula MercaCount en tu perfil.');
        return listRequest(this.env, request.headers.get('X-Access'), input);
      } : undefined,
      toolError,
      approvalTool: writable(this.env) && auth ? approvalTool : undefined,
      suggestApproval: auth && writable(this.env) && !permits(auth, scopesForTool(approvalTool)),
      oauthScopes: enabled(this.env) ? scopesForTool : undefined,
      advertiseWrite: cartWrite,
    });
    const transport = new WebStandardStreamableHTTPServerTransport({
      sessionIdGenerator: undefined, enableJsonResponse: true,
    });
    try {
      await server.connect(transport);
      const response = await transport.handleRequest(request, { parsedBody });
      // El SDK conserva _meta, pero descarta securitySchemes en la raíz del descriptor.
      if (parsedBody.method !== 'tools/list' || !enabled(this.env) || response.status !== 200) return response;
      const body = await response.json();
      for (const tool of body.result?.tools ?? []) {
        if (tool._meta?.securitySchemes) tool.securitySchemes = tool._meta.securitySchemes;
      }
      const headers = new Headers(response.headers);
      headers.delete('content-length');
      return Response.json(body, { headers });
    } finally {
      await server.close();
    }
  }
}

async function listRequest(env, token, input) {
  const status = input.proposalId;
  const url = 'https://api.mercacount.app/mcp/list-proposals' + (status ? '/' + status : '');
  const response = await fetch(url, {
    method: status ? 'GET' : 'POST', redirect: 'error', signal: AbortSignal.timeout(15000),
    headers: { Authorization: 'Bearer ' + token, 'X-MCP-Worker': env.MCP_INTROSPECTION_SECRET, 'Content-Type': 'application/json' },
    body: status ? undefined : JSON.stringify(input),
  });
  if (!response.ok) throw new UserError(({
    400: 'Revisa la operación, los envases y el código postal.',
    401: 'Vuelve a conectar el asistente.',
    403: 'Edición no autorizada o desactivada.',
    404: 'Lista, producto o propuesta no disponible.',
    409: 'Conflicto. Consulta la lista y prepara una operación nueva.',
    422: 'Agrupa productos repetidos. Pide elegir la línea exacta y su reparto. Para recurrentes solo cabe una compra puntual aparte.',
    503: 'Catálogo en sincronización. Inténtalo en unos minutos.',
  })[response.status] || 'No se pudo consultar la propuesta.');
  const result = await response.json();
  if (result.status !== 'pending') delete result.expiresAt;
  if (result.status === 'covered') result.message = 'Lista ya cubierta';
  for (const line of [...result.changes, ...result.covered]) {
    line.participantCount = line.participantIds.length;
    delete line.participants;
    delete line.participantIds;
  }
  return result;
}
