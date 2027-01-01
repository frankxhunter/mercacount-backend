import { z } from 'zod';

export class UserError extends Error {}

export function message(error) {
  return error instanceof UserError ? error.message :
    'Datos inesperados. Comprueba el formato de las respuestas de las API.';
}

class HttpError extends UserError {
  constructor(service, status, empty) {
    const hint = {
      401: `Actualiza el token de acceso de ${service} y reinicia el MCP.`,
      403: service === 'MercaCount' && empty
        ? 'Actualiza MERCACOUNT_TOKEN y reinicia el MCP.'
        : 'Comprueba el token de acceso y los permisos.',
      404: 'Recurso no disponible para esta cuenta.',
      409: 'Conflicto de versión. Vuelve a consultar el carrito.',
      429: 'Demasiadas consultas. Espera antes de repetir.',
    }[status] ?? 'Revisa la configuración y la disponibilidad del servicio.';
    super(`${service} (HTTP ${status}). ${hint}`);
    this.status = status;
    this.empty = empty;
  }
}

// No propagar cuerpos de error, cabeceras ni excepciones de red al cliente MCP.
async function request(fetchFn, service, url, { method = 'GET', headers, body } = {}) {
  let response, raw;
  try {
    response = await fetchFn(url, {
      method, redirect: 'error', signal: AbortSignal.timeout(15_000),
      headers: {
        Accept: 'application/json', 'Accept-Language': 'es',
        ...(body && { 'Content-Type': 'application/json' }), ...headers,
      },
      body: body && JSON.stringify(body),
    });
    raw = await response.text();
  } catch {
    throw new UserError(`No se pudo conectar con ${service}. Comprueba la red y el dominio.`);
  }
  if (!response.ok) throw new HttpError(service, response.status, !raw.trim());
  try {
    return JSON.parse(raw);
  } catch {
    throw new UserError(`Respuesta no válida de ${service}.`);
  }
}

const positiveInt = z.int().positive();
const text = z.string().trim().min(1);
function accessToken(value, key) {
  const token = value?.trim().replace(/^Bearer\s+/i, '');
  if (!token || /^Bearer$/i.test(token) || /\s/.test(token)) {
    throw new UserError(`Configura ${key} con un token de acceso vigente.`);
  }
  return token;
}

// La API valida el acceso. Si el JWT no se puede leer, esperamos su respuesta.
export function jwtClaims(token) {
  const parts = token.split('.');
  if (parts.length !== 3) return;
  try {
    return JSON.parse(Buffer.from(parts[1], 'base64url').toString('utf8'));
  } catch {
    return undefined;
  }
}

function needsRefresh(token, key) {
  if (!token) return true;
  const exp = jwtClaims(accessToken(token, key))?.exp;
  return Number.isFinite(exp) && exp * 1000 - Date.now() < 60_000;
}

const listsSchema = z.array(z.object({ id: positiveInt, name: text, defaultStore: text.optional() }));
const itemsSchema = z.array(z.object({
  id: positiveInt, quantity: positiveInt, state: z.enum(['active', 'scheduled']),
  kind: z.enum(['once', 'recurring']).optional(),
  recurrence: z.object({ every: positiveInt, unit: text }).nullish(),
  nextAppearance: text.nullish(),
  product: z.object({ id: positiveInt.optional(), externalId: text, store: text.optional(), name: text, packaging: text.nullish() }),
}));

const pair = z.object({ token: text, refreshToken: text });
const mercadonaPair = z.object({
  token: text, refreshToken: text, customer: z.union([text, positiveInt]).nullish(),
});

export function mercacount(env, fetchFn = fetch, store) {
  const origin = env.MERCACOUNT_ORIGIN || 'https://api.mercacount.app';
  if (!['https://api.mercacount.app', 'http://localhost:8080', 'http://127.0.0.1:8080'].includes(origin)) {
    throw new UserError('MERCACOUNT_ORIGIN debe apuntar a https://api.mercacount.app o al backend local en el puerto 8080.');
  }
  let session = { token: env.MERCACOUNT_TOKEN, refreshToken: env.MERCACOUNT_REFRESH_TOKEN };
  let renewing;

  async function refresh() {
    const refreshToken = accessToken(session.refreshToken, 'MERCACOUNT_REFRESH_TOKEN');
    try {
      return pair.parse(await request(fetchFn, 'MercaCount', origin + '/api/auth/refresh', {
        method: 'POST', body: { refreshToken },
      }));
    } catch (error) {
      if (error instanceof HttpError && [401, 403].includes(error.status)) {
        throw new UserError('Renovación rechazada. Vuelve a vincular MercaCount con una sesión nueva.');
      }
      throw error;
    }
  }

  // La rotación invalida el refresh anterior. Compartir la renovación entre peticiones.
  function renew() {
    renewing ??= (async () => {
      const next = store ? await store.rotate(session, refresh) : await refresh();
      session = pair.parse(next);
      return session;
    })().finally(() => { renewing = undefined; });
    return renewing;
  }

  let initialized = false;
  async function get(path) {
    if (!initialized) {
      const saved = store?.read();
      if (saved) session = pair.parse(saved);
      initialized = true;
    }
    const read = ({ token }) => request(fetchFn, 'MercaCount', origin + '/api' + path, {
      headers: { Authorization: 'Bearer ' + accessToken(token, 'MERCACOUNT_TOKEN') },
    });
    const current = session;
    if (current.refreshToken && needsRefresh(current.token, 'MERCACOUNT_TOKEN')) return read(await renew());
    try {
      return await read(current);
    } catch (error) {
      const expired = error instanceof HttpError &&
        (error.status === 401 || (error.status === 403 && error.empty));
      if (!expired || !current.refreshToken) throw error;
      return read(current === session ? await renew() : session);
    }
  }

  return {
    origin,
    lists: async () => listsSchema.parse(await get('/lists')),
    async comparison(listId, policy, stores) {
      const params = new URLSearchParams({ policy, ...(stores && { stores: stores.join(',') }) });
      const offer = z.object({
        product: z.object({ id: positiveInt, store: text, name: text, packaging: text.nullish(),
          warehouseCode: text.nullish(), consultedAt: text.nullish(), validUntil: text.nullish() }),
        quantity: positiveInt, totalCents: z.int().nonnegative(), perUnitCents: z.int().nonnegative(),
        size: z.object({ amount: z.number(), unit: text }).nullable(),
      });
      const report = z.object({
        stores: z.array(text).optional(), unavailableStores: z.array(text).optional(), diaPartial: z.boolean().optional(),
        advisoryStores: z.record(text, text).optional(), rankedStores: z.array(text).optional(),
        optimizedStores: z.array(text).optional(), marginCents: z.int().nonnegative().optional(),
        totals: z.record(text, z.object({ cents: z.int().nonnegative(), count: z.int().nonnegative() })).optional(),
        name: text, lidlStore: text.nullish(), compared: z.int().nonnegative(), originalCents: z.int().nonnegative(),
        mercadonaCents: z.int().nonnegative(), lidlCents: z.int().nonnegative(), optimizedCents: z.int().nonnegative(),
        lines: z.array(z.object({ itemId: positiveInt, withinMargin: z.boolean().optional(), otherZone: z.boolean().optional(), original: offer, matches: z.record(text, z.object({ status: text, selected: offer.nullable() })).optional(), match: z.object({ status: text, selected: offer.nullable() }) })),
      }).parse(await get('/lists/' + positiveInt.parse(listId) + '/comparison?' + params));
      return { ...report, listId, policy, pending: report.lines.length - report.compared,
        reviewUrl: 'https://www.mercacount.app/lists/' + listId + '/comparison?' + params,
        lines: report.lines.map(({ itemId, original, matches, withinMargin, otherZone, match: { selected, status } }) => ({
          itemId, original, selected, status, withinMargin, otherZone, ...(matches && { matches }),
          cheapestStore: !selected || withinMargin ? null : (selected.totalCents < original.totalCents ? selected : original).product.store,
        })) };
    },
    async search(q, page, size, store = 'mercadona', listId) {
      try {
        const data = await get('/catalog/search?' + new URLSearchParams({ q, page, size, store, ...(listId ? { listId } : {}) }));
        const items = z.array(z.object({
          id: positiveInt, store: text.optional(), name: text, packaging: text.nullish(), unitPriceCents: z.int().nonnegative(),
          referencePriceCents: z.int().nullish(), referenceFormat: text.nullish(), related: z.boolean().optional(),
        })).parse(data.items);
        return { page, size, total: z.int().nonnegative().parse(data.total),
          ...(data.diaWarning ? { diaWarning: text.parse(data.diaWarning) } : {}),
          ...(data.lidlStore ? { lidlStore: text.parse(data.lidlStore) } : {}),
          items: items.map(({ id, ...product }) => ({ productId: id, ...product })) };
      } catch (error) {
        if (error.status === 400) throw new UserError(listId ? 'Revisa la zona de compra de la lista o del perfil.' : 'Configura el código postal en tu perfil de MercaCount.');
        if (error.status === 503) throw new UserError('Catálogo en sincronización. Vuelve a buscar en unos minutos.');
        throw error;
      }
    },
    async items(listId, includeScheduled) {
      const items = itemsSchema.parse(await get(`/lists/${positiveInt.parse(listId)}/items`));
      // La exportación conserva su instantánea original incluso entre versiones del Worker.
      if (includeScheduled === undefined) return items.filter(item => item.state === 'active' && (item.product.store ?? 'mercadona') === 'mercadona')
        .map(({ id, quantity, product: { id: internal, store, ...product } }) => ({ itemId: id, quantity, ...product }));
      return items.filter(item => includeScheduled || item.state === 'active').map(({ id, product, ...detail }) => ({
        itemId: id, productId: product.id, ...detail, store: product.store, externalId: product.externalId, name: product.name, packaging: product.packaging,
      }));
    },
  };
}

export const productId = z.string().regex(/^\d{1,30}(?:\.\d{1,10})?$/);
const cartSchema = z.object({
  id: z.union([text, positiveInt]),
  version: z.int().nonnegative(),
  open_order_id: z.union([text, positiveInt]).nullable(),
  lines: z.array(z.object({
    product: z.object({ id: productId, display_name: text }),
    quantity: z.number().positive(), sources: z.array(z.string()),
  })),
});

function customerFromToken(token) {
  const claims = jwtClaims(token);
  return claims?.customer_uuid ?? claims?.customer_id;
}

export function mercadona(env, fetchFn = fetch, store) {
  const storeOrigin = 'https://tienda.mercadona.es/api';
  const device = env.MERCADONA_DEVICE_ID;
  let session = {
    token: env.MERCADONA_TOKEN, refreshToken: env.MERCADONA_REFRESH_TOKEN,
    customer: env.MERCADONA_CUSTOMER_ID,
  };
  let renewing;

  // La renovación devuelve access_token, refresh_token y customer_id; el refresh rota.
  async function refresh() {
    const refreshToken = accessToken(session.refreshToken, 'MERCADONA_REFRESH_TOKEN');
    let result;
    try {
      result = await request(fetchFn, 'Mercadona', storeOrigin + '/auth/tokens/', {
        method: 'POST', body: { refresh_token: refreshToken },
      });
    } catch (error) {
      if (error instanceof HttpError && [400, 401, 403].includes(error.status)) {
        throw new UserError('Renovación de Mercadona rechazada. Vuelve a vincular Mercadona con un nuevo MERCADONA_REFRESH_TOKEN.');
      }
      throw error;
    }
    return mercadonaPair.parse({
      token: result.access_token,
      refreshToken: result.refresh_token ?? session.refreshToken,
      customer: result.customer_id ?? session.customer,
    });
  }

  function renew() {
    renewing ??= (async () => {
      const next = mercadonaPair.parse(store ? await store.rotate(session, refresh) : await refresh());
      session = {
        token: next.token, refreshToken: next.refreshToken,
        customer: next.customer ?? session.customer,
      };
      return session;
    })().finally(() => { renewing = undefined; });
    return renewing;
  }

  let initialized = false;
  function hydrate() {
    if (initialized) return;
    initialized = true;
    const saved = store?.read();
    if (saved) {
      const next = mercadonaPair.parse(saved);
      session = {
        token: next.token, refreshToken: next.refreshToken,
        customer: next.customer ?? session.customer,
      };
    }
  }

  // El JWT solo aporta un identificador de ruta. Mercadona valida el acceso.
  function customerPath(current) {
    const fromToken = () => customerFromToken(accessToken(current.token, 'MERCADONA_TOKEN'));
    const customer = current.customer != null
      ? String(current.customer).trim()
      : fromToken();
    if (!customer || !/^[a-zA-Z0-9-]+$/.test(customer)) {
      throw new UserError('El token no aporta un identificador de cliente válido. Configura MERCADONA_CUSTOMER_ID.');
    }
    return `/customers/${customer}/cart/`;
  }

  async function authorized(route, options) {
    hydrate();
    const call = async current => request(fetchFn, 'Mercadona', storeOrigin + route(current), {
      ...options,
      headers: {
        Authorization: 'Bearer ' + accessToken(current.token, 'MERCADONA_TOKEN'),
        ...(device && { 'X-Customer-Device-Id': device }),
      },
    });
    const current = session;
    if (current.refreshToken && needsRefresh(current.token, 'MERCADONA_TOKEN')) return call(await renew());
    try {
      return await call(current);
    } catch (error) {
      const expired = error instanceof HttpError && error.status === 401;
      if (!expired || !current.refreshToken || options?.method === 'PUT') throw error;
      return call(current === session ? await renew() : session);
    }
  }

  return {
    async cart() {
      const cart = cartSchema.parse(await authorized(customerPath));
      if (new Set(cart.lines.map(line => line.product.id)).size !== cart.lines.length) {
        throw new UserError('Hay varias líneas para la misma referencia en Mercadona. Revisa el carrito.');
      }
      return cart;
    },
    async product(id) {
      try {
        return await authorized(() => `/products/${productId.parse(id)}/?lang=es`);
      } catch (error) {
        if (error instanceof HttpError && error.status === 404) return null;
        throw error;
      }
    },
    async update(body) {
      if (!body.lines.length) throw new UserError('No se puede enviar un carrito vacío.');
      await authorized(customerPath, { method: 'PUT', body });
    },
  };
}
