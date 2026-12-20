import { UserError } from '../clients.mjs';
import { writable } from './oauth.mjs';

const prefix = 'proposal:';
const unavailable = () => Response.json({ error: 'Propuesta no disponible.' }, { status: 404 });

// Nunca aceptar una referencia de otro origen, ni siquiera si pertenece al mismo perfil.
export async function clear(storage, origin) {
  const keys = await storage.list({ prefix: origin ? prefix + origin + ':' : prefix });
  for (const key of keys.keys()) await storage.delete(key);
}

// Mantener solo una alarma por perfil y programar la siguiente expiración pendiente.
export async function expire(storage, store) {
  let next = Infinity;
  for (const key of (await storage.list({ prefix })).keys()) {
    const { expires } = await store.get(key);
    if (expires <= Date.now()) await storage.delete(key);
    else next = Math.min(next, expires);
  }
  if (Number.isFinite(next)) await storage.setAlarm(next);
}

export function proposals(storage, store, origin, clientName, canWrite, verify) {
  return {
    remote: true,
    canWrite,
    async take(id) {
      if (!id) return clear(storage, origin);
      const key = prefix + origin + ':' + id;
      const previous = await store.get(key);
      if (!previous) return;
      if (previous.expires > Date.now() && !previous.approved)
        throw new UserError('Aprueba la propuesta en MercaCount antes de confirmar.');
      await storage.delete(key);
      return previous;
    },
    async save(value) {
      if (!canWrite) return;
      const alarm = await storage.getAlarm();
      if (alarm === null || alarm > value.expires) await storage.setAlarm(value.expires);
      await store.put(prefix + origin + ':' + value.id, { ...value, clientName, approved: false });
      return { reviewUrl: 'https://www.mercacount.app/profile/integrations/mcp/proposals/' + value.id };
    },
    verify,
  };
}

export async function review(storage, store, env, id, decision) {
  const records = await storage.list({ prefix });
  const key = [...records.keys()].find(name => name.endsWith(':' + id));
  if (!key) return unavailable();
  const proposal = await store.get(key);
  if (proposal.id !== id || proposal.expires <= Date.now()) {
    await storage.delete(key);
    return unavailable();
  }
  if (decision !== undefined) {
    if (typeof decision.approved !== 'boolean') return new Response(null, { status: 400 });
    if (!decision.approved) await storage.delete(key);
    else {
      if (!writable(env)) return new Response(null, { status: 409 });
      await store.put(key, { ...proposal, approved: true });
    }
    return Response.json({ ok: true });
  }
  const { clientName, expires, approved, plan: { listId, changes, covered, skipped } } = proposal;
  return Response.json({
    clientName, previewId: id, expiresAt: new Date(expires).toISOString(), approved, listId,
    changes: changes.map(({ name, current, add, quantity }) => ({ name, current, add, quantity })),
    covered: covered.map(({ name, current, quantity }) => ({ name, current, quantity })),
    skipped: skipped.map(({ name, quantity, reason }) => ({ name, quantity, reason })),
  });
}
