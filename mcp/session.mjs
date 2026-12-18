import { createHash, randomUUID } from 'node:crypto';
import { closeSync, openSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { UserError } from './clients.mjs';

// El par rotado se asocia a la configuración inicial para no reutilizar otra cuenta.
export function sessionStore(env, file, field = 'MERCACOUNT') {
  const refreshToken = env[field + '_REFRESH_TOKEN'];
  if (!refreshToken) return;
  const key = createHash('sha256').update(JSON.stringify([
    env[field + '_ORIGIN'], env[field + '_TOKEN'], refreshToken,
  ])).digest('hex');

  function read() {
    try {
      const state = JSON.parse(readFileSync(file, 'utf8'));
      return state.key === key ? state.session : undefined;
    } catch (error) {
      if (error.code === 'ENOENT') return;
      throw new UserError('No se pudo leer la sesión local de MercaCount. Revisa mcp/.env.session.');
    }
  }

  async function rotate(current, refresh) {
    // npm run check y el servidor pueden compartir sesión. Solo uno puede rotarla.
    const lock = file + '.lock';
    const temp = file + '.' + randomUUID();
    let fd;
    try {
      fd = openSync(lock, 'wx', 0o600);
    } catch (error) {
      throw new UserError(error.code === 'EEXIST' ?
        'Otra renovación está en curso. Espera unos segundos y vuelve a consultar.' :
        'No se puede guardar la sesión de MercaCount. Comprueba los permisos de mcp/.');
    }
    try {
      const latest = read();
      if (latest && latest.refreshToken !== current.refreshToken) return latest;
      const session = await refresh();
      try {
        writeFileSync(temp, JSON.stringify({ key, session }), { flag: 'wx', mode: 0o600 });
        renameSync(temp, file);
      } catch {
        throw new UserError('MercaCount rotó los tokens pero no se pudieron guardar. Configura una sesión nueva.');
      }
      return session;
    } finally {
      closeSync(fd);
      rmSync(lock, { force: true });
      rmSync(temp, { force: true });
    }
  }
  return { read, rotate };
}
