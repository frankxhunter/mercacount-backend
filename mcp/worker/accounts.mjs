import { z } from 'zod';
import { mercacount, mercadona, UserError } from '../clients.mjs';

const token = z.string().trim().min(1).max(8192).regex(/^\S+$/);
const linkInput = z.strictObject({ refreshToken: token });
const shopInput = linkInput.extend({
  deviceId: z.string().regex(/^[\w.-]{1,128}$/).optional(),
});

function client(provider, saved, store, fetchFn) {
  if (provider === 'mercacount') {
    return mercacount({ MERCACOUNT_REFRESH_TOKEN: saved.refreshToken }, fetchFn, store);
  }
  return mercadona({
    MERCADONA_REFRESH_TOKEN: saved.refreshToken,
    MERCADONA_CUSTOMER_ID: saved.customer,
    MERCADONA_DEVICE_ID: saved.deviceId,
  }, fetchFn, store);
}

// Validar la nueva sesión antes de sustituir la anterior. Nunca guardar la
// credencial inicial si el servicio ya ha emitido otra al rotarla.
export async function link(provider, body, vault, fetchFn) {
  const input = (provider === 'mercacount' ? linkInput : shopInput).safeParse(body);
  if (!input.success) throw new UserError('Comprueba los datos de vinculación.');
  const { refreshToken, deviceId } = input.data;
  let rotated;
  const candidate = client(provider, { refreshToken, deviceId }, {
    read: () => undefined,
    rotate: async (_, refresh) => (rotated = await refresh()),
  }, fetchFn);
  if (provider === 'mercacount') await candidate.lists();
  else await candidate.cart();
  await vault.remove('preview');
  await vault.put(provider, { ...rotated, deviceId });
}

export async function accounts(vault, fetchFn) {
  async function load(provider) {
    const saved = await vault.get(provider);
    if (!saved) {
      const missing = async () => { throw new UserError('Vincula la cuenta de ' + provider + ' antes de continuar.'); };
      return { lists: missing, items: missing, cart: missing, product: missing, update: missing };
    }
    return client(provider, saved, {
      read: () => saved,
      async rotate(_, refresh) {
        const next = await refresh();
        await vault.put(provider, { ...next, deviceId: saved.deviceId });
        return next;
      },
    }, fetchFn);
  }
  return { source: await load('mercacount'), shop: await load('mercadona'), previews: vault.previews };
}
