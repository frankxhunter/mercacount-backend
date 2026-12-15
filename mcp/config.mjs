import { fileURLToPath } from 'node:url';
import { sessionStore } from './session.mjs';
import { loadEnvFile } from 'node:process';
import { mercacount, mercadona, UserError } from './clients.mjs';

export function clients() {
  try {
    loadEnvFile(new URL('./.env', import.meta.url));
  } catch (error) {
    if (error.code !== 'ENOENT') throw new UserError('No se pudo leer mcp/.env.');
  }
  const store = sessionStore(process.env, fileURLToPath(new URL('./.env.session', import.meta.url)));
  const shopStore = sessionStore(process.env, fileURLToPath(new URL('./.mercadona.session', import.meta.url)), 'MERCADONA');
  return { source: mercacount(process.env, fetch, store), shop: mercadona(process.env, fetch, shopStore) };
}

export { message } from './clients.mjs';
