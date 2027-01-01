import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { z } from 'zod';
import { message } from './clients.mjs';
import { describeCart, transfer } from './transfer.mjs';

const chains = ['mercadona', 'lidl', 'carrefour', 'dia'];
const selections = chains.reduce((sets, chain) => [...sets, ...sets.map(set => [...set, chain])], [[]])
  .slice(1).map(set => set.join(',')).map(value => value === 'mercadona,lidl' ? 'both' : value);

export function createServer({ source, shop, previews }, { oauthScopes, advertiseWrite = true, approvalTool, suggestApproval, listChanges, toolError } = {}) {
  const server = new McpServer({ name: 'mercacount', version: '1.0.0' });
  const exporter = transfer(source, shop, Date.now, previews);
  const review = previews?.remote
    ? ' Si hay reviewUrl, muéstrala al usuario para que apruebe los cambios en MercaCount. Sin enlace solo se puede consultar la vista previa.'
    : '';
  const listInput = { listId: z.int().positive().describe('ID devuelto por mercacount_listas') };

  function tool(name, description, inputSchema, run, readOnlyHint = true) {
    if (!readOnlyHint && !advertiseWrite && !name.startsWith('mercacount_')) return;
    const scopes = oauthScopes?.(name);
    server.registerTool(name, {
      ...(scopes && { _meta: { securitySchemes: [{ type: 'oauth2', scopes }] } }),
      description, inputSchema,
      annotations: { readOnlyHint, destructiveHint: !readOnlyHint, openWorldHint: true },
    }, async input => {
      try {
        if (toolError) return toolError;
        const data = await run(input);
        if (suggestApproval && name === 'mercadona_preparar_exportacion' && data.changes.length) {
          data.missingScope = 'cart:write';
          data.nextStep = 'Si el usuario quiere exportar, llama a ' + approvalTool + ' con el mismo listId para solicitar autorización.';
        }
        return { content: [{ type: 'text', text: JSON.stringify(data) }], structuredContent: data };
      } catch (error) {
        return { isError: true, content: [{ type: 'text', text: message(error) }] };
      }
    });
  }

  tool('mercacount_listas', 'Enumera las listas de compra de la cuenta de MercaCount.', {},
    async () => ({ lists: await source.lists() }));
  tool('mercacount_articulos', 'Lee activos y opcionalmente programados. Se reactivan los recurrentes vencidos. Usa itemId para editar y productId para añadir. externalId es de la tienda.',
    { ...listInput, includeScheduled: z.boolean().optional() },
    async ({ listId, includeScheduled }) => ({ listId, items: await source.items(listId, includeScheduled ?? false) }));
  tool('mercacount_comparar_precios',
    'Compara de dos a cuatro cadenas y la combinación más barata. Incluye las tiendas de los artículos originales. standard admite marcas blancas, exact exige el mismo nombre y cheapest prioriza el menor coste equivalente. Usa totals por tienda en céntimos con count de líneas. Usa solo rankedStores para clasificar cestas completas. Si está vacío o las dos primeras difieren menos de marginCents, evita declarar ganadora. advisoryStores son referencias fuera del ahorro. Indica optimizedStores, sin desplazamientos, y respeta withinMargin. originalCents y optimizedCents cubren las líneas con alternativa. Indica pendientes, precios de referencia de Carrefour vía ORDO y si diaPartial es true. Para crear una lista optimizada o sustituir productos, muestra reviewUrl para que el usuario revise y confirme en la app. Esta consulta solo lee.',
    { ...listInput, stores: z.array(z.enum(chains)).min(2).max(4).optional(), policy: z.enum(['standard', 'exact', 'cheapest']).default('standard') },
    ({ listId, policy, stores }) => source.comparison(listId, policy, stores));
  const query = z.string().trim().min(1).max(100);
  tool('mercacount_buscar_productos',
    'Usa store según defaultStore de la lista. Incluye listId para usar la zona de esa lista. Sin listId se usa el perfil. En Carrefour (vía ORDO) y Dia los precios online son orientativos. En Lidl indica la tienda de referencia de lidlStore cuando se devuelva. Los resultados con related=true son alternativas. Confirma antes de sustituir un producto. Reutiliza consultas repetidas. Pregunta por formatos ambiguos y restricciones. Nunca deduzcas el contenido del precio.',
    { listId: listInput.listId.optional(), store: z.enum(selections).default('mercadona'), q: z.union([query, z.array(query).min(1).max(5)]).describe('Producto o grupo de hasta cinco consultas'), page: z.int().min(0).max(1000).default(0), size: z.int().min(1).max(20).default(10) },
    async ({ q, page, size, store, listId }) => {
      if (typeof q === 'string') return source.search(q, page, size, store, listId);
      const results = [];
      for (const term of new Set(q.map(t => t.toLowerCase()))) {
        results.push({ q: term, ...await source.search(term, page, size, store, listId) });
      }
      return { results };
    });
  if (listChanges) {
    const id = z.int().positive();
    tool('mercacount_preparar_cambios',
      'Solo ante una petición explícita de editar. add, ensure y remove se aplican de inmediato sin enlace. Un lote con set requiere aprobación completa. Añade para todos por defecto. Usa onlyMe únicamente si el usuario indica que es solo para él. Elige lista por ID, pregunta por homónimos. Para recetas ajusta raciones, agrupa antes de redondear a envases, convierte solo unidades equivalentes y usa ensure. Pregunta en bloque por tamaños desconocidos, restricciones y dudas antes de preparar. Omite solo con permiso o si ya lo tienen en casa. Muestra cambios, cubiertos y omisiones, confirma solo lo aplicado. Comparte reviewUrl únicamente si el estado es pending. Vuelve a leer antes de exportar por separado.',
      { ...listInput, operationId: z.string().regex(/^[a-zA-Z0-9_-]{1,80}$/).describe('Identificador único, repetir solo para reintentos idénticos'),
        changes: z.array(z.strictObject({
          op: z.enum(['add', 'ensure', 'set', 'remove']).describe('add suma, ensure cubre un mínimo, set fija y remove elimina'),
          productId: id.optional().describe('Solo add y ensure'), itemId: id.optional().describe('Solo set y remove'),
          quantity: id.optional().describe('Envases enteros, obligatorio excepto en remove'),
          recipeAmount: z.string().max(100).optional().describe('Cantidad de la receta, por ejemplo 600 g'),
          onlyMe: z.boolean().optional().describe('Solo add y ensure. Por defecto se reparte entre todos los miembros. true solo si se pide expresamente para uno mismo.'),
          separate: z.boolean().optional().describe('Solo con permiso para separar una compra puntual de una recurrente'),
        })).min(1).max(50), skipped: z.array(z.string().trim().min(1).max(160)).max(50).optional() },
      input => listChanges(input), false);
    tool('mercacount_estado_cambios', 'Consulta el estado de una operación propia sin repetirla.',
      { proposalId: z.uuid() }, input => listChanges(input));
  }
  tool('mercadona_carrito', 'Consulta el carrito de Mercadona sin cambiarlo.', {},
    async () => describeCart(await shop.cart()));
  tool('mercadona_preparar_exportacion',
    'Calcula lo que falta para cubrir la lista sin reducir cantidades ni borrar productos. Muestra al usuario cambios y omisiones, y pide confirmación antes de exportar. La última vista previa dura cinco minutos.' + review,
    listInput, ({ listId }) => exporter.preview(listId));
  if (approvalTool) {
    tool(approvalTool,
      'Para exportar una lista solicita los permisos necesarios, prepara una propuesta nueva y muestra reviewUrl al usuario. Sustituye la propuesta anterior. No modifica el carrito.',
      listInput, ({ listId }) => exporter.preview(listId), false);
  }
  tool('mercadona_confirmar_exportacion',
    'Solo con aprobación explícita del usuario tras ver los cambios y omisiones. Actualiza el carrito una vez y comprueba el resultado. No tramita pedidos ni paga.',
    { previewId: z.uuid(), confirmar: z.literal(true) },
    ({ previewId }) => exporter.confirm(previewId), false);

  return server;
}
