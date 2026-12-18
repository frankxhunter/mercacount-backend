import { createInterface } from 'node:readline/promises';
import { pathToFileURL } from 'node:url';
import { clients, message } from './config.mjs';
import { UserError } from './clients.mjs';
import { transfer } from './transfer.mjs';

async function confirm() {
  const prompt = createInterface({ input: process.stdin, output: process.stdout });
  try {
    const answer = await prompt.question('¿Añadir los artículos indicados al carrito de Mercadona? [s/N] ');
    return /^(s|sí|si)$/iu.test(answer.trim());
  } finally {
    prompt.close();
  }
}

export async function exportList(name, { source, shop }, ask = confirm, log = console.log) {
  const normalize = value => value.trim().normalize('NFC').toLocaleLowerCase('es');
  if (!name?.trim()) throw new UserError('Indica el nombre de la lista, por ejemplo «Familia».');
  const matches = (await source.lists()).filter(list => normalize(list.name) === normalize(name));
  if (!matches.length) throw new UserError('No se encontró una lista con ese nombre.');
  if (matches.length > 1) throw new UserError('Hay varias listas con ese nombre. Selecciona la lista por ID desde el MCP.');

  const exporter = transfer(source, shop);
  const plan = await exporter.preview(matches[0].id);
  for (const item of plan.changes) log(`Añadir ${item.add} × ${item.name} (${item.current} → ${item.quantity})`);
  for (const item of plan.covered) log(`Ya en el carrito: ${item.current} × ${item.name}`);
  for (const item of plan.skipped) log(`Omitido: ${item.quantity} × ${item.name} — ${item.reason}`);
  if (!plan.previewId) return log('No hay artículos que añadir automáticamente.');
  if (!await ask()) return log('Cancelado. El carrito sigue igual.');
  const result = await exporter.confirm(plan.previewId);
  log(`Carrito verificado. Referencias actualizadas: ${result.changes.length}. Omitidas: ${result.skipped.length}.`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    await exportList(process.argv[2], clients());
  } catch (error) {
    console.error(message(error));
    process.exitCode = 1;
  }
}
