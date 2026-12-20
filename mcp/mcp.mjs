import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { z } from 'zod';
import { message } from './clients.mjs';
import { describeCart, transfer } from './transfer.mjs';

export function createServer({ source, shop, previews }, { oauthScopes, advertiseWrite = true } = {}) {
  const server = new McpServer({ name: 'mercacount', version: '1.0.0' });
  const exporter = transfer(source, shop, Date.now, previews);
  const review = previews?.remote
    ? ' Si hay reviewUrl, muéstrala al usuario para que apruebe los cambios en MercaCount. Sin enlace solo se puede consultar la vista previa.'
    : '';
  const listInput = { listId: z.int().positive().describe('ID devuelto por mercacount_listas') };

  function tool(name, description, inputSchema, run, readOnlyHint = true) {
    if (!readOnlyHint && !advertiseWrite) return;
    const scopes = oauthScopes?.(name);
    server.registerTool(name, {
      ...(scopes && { _meta: { securitySchemes: [{ type: 'oauth2', scopes }] } }),
      description, inputSchema,
      annotations: { readOnlyHint, destructiveHint: !readOnlyHint, openWorldHint: true },
    }, async input => {
      try {
        const data = await run(input);
        return { content: [{ type: 'text', text: JSON.stringify(data) }], structuredContent: data };
      } catch (error) {
        return { isError: true, content: [{ type: 'text', text: message(error) }] };
      }
    });
  }

  tool('mercacount_listas', 'Enumera las listas de compra de la cuenta de MercaCount.', {},
    async () => ({ lists: await source.lists() }));
  tool('mercacount_articulos', 'Extrae artículos activos con cantidades e identificadores de Mercadona. MercaCount reactiva los recurrentes vencidos al leer.', listInput,
    async ({ listId }) => ({ listId, items: await source.items(listId) }));
  tool('mercadona_carrito', 'Consulta el carrito de Mercadona sin cambiarlo.', {},
    async () => describeCart(await shop.cart()));
  tool('mercadona_preparar_exportacion',
    'Calcula lo que falta para cubrir la lista sin reducir cantidades ni borrar productos. Muestra al usuario cambios y omisiones, y pide confirmación antes de exportar. La última vista previa dura cinco minutos.' + review,
    listInput, ({ listId }) => exporter.preview(listId));
  tool('mercadona_confirmar_exportacion',
    'Solo con aprobación explícita del usuario tras ver los cambios y omisiones. Actualiza el carrito una vez y comprueba el resultado. No tramita pedidos ni paga.',
    { previewId: z.uuid(), confirmar: z.literal(true) },
    ({ previewId }) => exporter.confirm(previewId), false);

  return server;
}
