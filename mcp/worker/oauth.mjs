const issuer = 'https://api.mercacount.app';
const site = 'https://www.mercacount.app';
const resource = site + '/mcp';
export const metadataPath = '/.well-known/oauth-protected-resource/mcp';

const lists = ['lists:read'];
const listWrite = [...lists, 'lists:write'];
const read = [...lists, 'cart:read'];
const write = [...read, 'cart:write'];
export const approvalTool = 'mercadona_solicitar_aprobacion';
const permissions = new Map([
  ['mercacount_listas', lists],
  ['mercacount_articulos', lists],
  ['mercacount_comparar_precios', lists],
  ['mercacount_buscar_productos', lists],
  ['mercacount_preparar_cambios', listWrite],
  ['mercacount_estado_cambios', listWrite],
  ['mercadona_carrito', ['cart:read']],
  ['mercadona_preparar_exportacion', read],
  [approvalTool, write],
  ['mercadona_confirmar_exportacion', write],
]);

export const enabled = env => env.OAUTH_ENABLED === 'true';
export const listWritable = env => enabled(env) && env.LIST_WRITE_ENABLED === 'true';
export const writable = env => env.CART_WRITE_ENABLED === 'true';
export const scopesForTool = name => permissions.get(name);
export const required = body => body?.method === 'tools/call' && typeof body.params?.name === 'string'
  ? scopesForTool(body.params.name) : undefined;

// El descubrimiento inicial solo pide listas. Mercadona requiere una sesión vinculada.
export const initialScopes = env => listWritable(env) ? listWrite : lists;

export function metadata(env) {
  if (!enabled(env)) return new Response(null, { status: 404 });
  return Response.json({ resource, authorization_servers: [issuer], scopes_supported: initialScopes(env) });
}

export function challenge(env, status = 401, scopes = initialScopes(env)) {
  const params = [];
  if (enabled(env)) params.push('resource_metadata="' + site + metadataPath + '"');
  if (status === 403) params.push('error="insufficient_scope"');
  if (params.length) params.push('scope="' + scopes.join(' ') + '"');
  return new Response(null, { status, headers: { 'WWW-Authenticate': 'Bearer' + (params.length ? ' ' + params.join(', ') : '') } });
}

// ChatGPT necesita el desafío dentro del resultado de la herramienta para volver a autorizar.
export function consentChallenge(env, auth, requiredScopes) {
  // El cliente puede sustituir el token al ampliar permisos. Conservar los ya concedidos.
  const scopes = [...new Set([...auth.scopes, ...requiredScopes])];
  const header = challenge(env, 403, scopes).headers.get('WWW-Authenticate');
  const cart = requiredScopes.includes('cart:read');
  const edit = requiredScopes.includes('cart:write');
  const text = edit ? 'Autoriza «Solicitar cambios en el carrito» y ambas lecturas en MercaCount.' :
    cart ? 'Autoriza «Consultar el carrito» en MercaCount.' :
      'Autoriza la lectura y edición de listas en MercaCount.';
  const description = edit ? 'Authorize cart changes' : cart ? 'Authorize cart access' : 'Authorize list changes';
  return {
    isError: true,
    content: [{ type: 'text', text: text + ' Después repite la solicitud.' }],
    _meta: { 'mcp/www_authenticate': [header + ', error_description="' + description + ' in MercaCount"'] },
  };
}

export function permits(auth, scopes) {
  return !scopes || scopes.every(s => auth.scopes.includes(s));
}

export async function introspect(env, token) {
  if (!enabled(env) || !token || !/^[\w-]{32,1024}$/.test(token)) return null;
  if (!/^[a-f0-9]{64}$/.test(env.MCP_INTROSPECTION_SECRET)) throw new Error('Missing configuration');
  const response = await fetch(issuer + '/oauth2/introspect', {
    method: 'POST', redirect: 'error', signal: AbortSignal.timeout(5000),
    headers: { Authorization: 'Basic ' + btoa('mcp-worker:' + env.MCP_INTROSPECTION_SECRET) },
    body: new URLSearchParams({ token, token_type_hint: 'access_token' }),
  });
  if (!response.ok) throw new Error('Introspection unavailable');
  const data = await response.json();
  if (data.active !== true || data.iss !== issuer || data.token_type !== 'Bearer' ||
      !Array.isArray(data.aud) || data.aud.length !== 1 || data.aud[0] !== resource ||
      !Number.isSafeInteger(data.exp) || data.exp * 1000 <= Date.now() ||
      typeof data.sub !== 'string' || !/^[1-9]\d{0,18}$/.test(data.sub) ||
      typeof data.client_id !== 'string' || !data.client_id.trim() ||
      typeof data.authorization_id !== 'string' || !/^[\w-]{1,128}$/.test(data.authorization_id) ||
      typeof data.scope !== 'string') return null;
  const scopes = data.scope.split(' ');
  if (!scopes.some(s => read.includes(s)) || scopes.some(s => !write.includes(s) && s !== 'lists:write' && s !== 'offline_access')) return null;
  return { user: data.sub, id: data.authorization_id, client: data.client_id, expires: data.exp * 1000,
    label: typeof data.client_name === 'string' && data.client_name.trim() ? data.client_name : data.client_id, scopes };
}
