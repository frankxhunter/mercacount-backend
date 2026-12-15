import { createInterface } from 'node:readline/promises';
import { Writable } from 'node:stream';

const [command, arg] = process.argv.slice(2);
const admin = ['alta', 'revocar'].includes(command);
const provider = ['mercacount', 'mercadona'].includes(arg);
const usage = 'Uso: npm run cuenta -- alta | revocar <id> | estado | vincular <mercacount|mercadona> | desvincular <mercacount|mercadona>';

async function secret(name) {
  if (process.env[name]) return process.env[name];
  if (!process.stdin.isTTY) throw new Error('Falta ' + name);
  process.stderr.write(name + ' (oculto): ');
  const rl = createInterface({
    input: process.stdin, terminal: true, historySize: 0,
    output: new Writable({ write(chunk, encoding, done) { done(); } }),
  });
  const abort = new AbortController();
  rl.on('SIGINT', () => abort.abort());
  try {
    const value = (await rl.question('', { signal: abort.signal })).trim();
    if (!value) throw new Error('Falta ' + name);
    return value;
  } finally {
    rl.close();
    process.stderr.write('\n');
  }
}

async function main() {
  let path, method, data;
  if (command === 'alta') [path, method] = ['/admin/users', 'POST'];
  else if (command === 'revocar' && /^[a-f0-9]{64}$/.test(arg)) [path, method] = ['/admin/users/' + arg, 'DELETE'];
  else if (command === 'estado') [path, method] = ['/account', 'GET'];
  else if (command === 'vincular' && provider) [path, method] = ['/account/' + arg, 'PUT'];
  else if (command === 'desvincular' && provider) [path, method] = ['/account/' + arg, 'DELETE'];
  else throw new Error(usage);

  const url = URL.parse(process.env.MCP_URL);
  if (!url || url.username || url.password || url.search || url.hash || !['/', '/mcp'].includes(url.pathname) ||
      !(url.protocol === 'https:' || (url.protocol === 'http:' && ['localhost', '127.0.0.1'].includes(url.hostname)))) {
    throw new Error('Configura MCP_URL con la URL HTTPS del Worker o http://127.0.0.1:8787 en local.');
  }
  const key = await secret(admin ? 'ADMIN_KEY' : 'MERCACOUNT_MCP_TOKEN');
  if (method === 'PUT') {
    data = { refreshToken: await secret(arg.toUpperCase() + '_REFRESH_TOKEN') };
    if (arg === 'mercadona') {
      data.deviceId = process.env.MERCADONA_DEVICE_ID || undefined;
    }
  }
  const response = await fetch(new URL(path, url), {
    method, redirect: 'error', signal: AbortSignal.timeout(45000),
    headers: { Authorization: 'Bearer ' + key, 'Content-Type': 'application/json' },
    body: data && JSON.stringify(data),
  });
  if (!response.ok) {
    if (response.status === 401) throw new Error('Clave incorrecta o revocada.');
    throw new Error('HTTP ' + response.status + '. Comprueba la configuración y las credenciales de la cuenta.');
  }
  const result = await response.json();
  if (command === 'alta') {
    console.log('ID para revocación:', result.id);
    console.log('Clave personal (solo se muestra una vez):', result.apiKey);
  } else console.log(result);
}

main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
