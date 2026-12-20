import { randomUUID } from 'node:crypto';
import { isDeepStrictEqual } from 'node:util';
import { productId, UserError } from './clients.mjs';

export function describeCart(cart) {
  return {
    openOrder: cart.open_order_id !== null,
    lines: cart.lines.map(({ product, quantity }) => ({
      externalId: product.id, name: product.display_name, quantity,
    })),
  };
}

function groupItems(items) {
  const groups = new Map();
  for (const { externalId, name, packaging, quantity } of items) {
    const group = groups.get(externalId);
    if (!group) {
      groups.set(externalId, { externalId, name, packaging, quantity });
    } else {
      if (group.name !== name || group.packaging !== packaging || !Number.isSafeInteger(group.quantity + quantity)) {
        throw new UserError('Hay datos incompatibles para una misma referencia en MercaCount.');
      }
      group.quantity += quantity;
    }
  }
  return [...groups.values()];
}

async function checkProduct(shop, item, current) {
  if (!productId.safeParse(item.externalId).success) return 'Referencia no reconocida';
  const product = await shop.product(item.externalId);
  if (!product || product.published !== true) return 'No disponible';
  if (product.id !== item.externalId || product.display_name?.trim() !== item.name ||
      (product.packaging?.trim() || null) !== (item.packaging || null)) {
    return 'La ficha de Mercadona no coincide con la lista';
  }
  const price = product.price_instructions;
  if (price?.unit_selector !== true || price.selling_method !== 0 || price.bunch_selector ||
      !Number.isSafeInteger(current)) return 'Revisar el peso o formato en la tienda';
  if (product.limit != null && item.quantity > product.limit) return 'Supera el límite de Mercadona';
}

// Esperar también a las renovaciones en curso si otra lectura falla. Así no
// pueden terminar después de desvincular una cuenta o iniciar otra operación.
async function completeAll(requests) {
  const results = await Promise.allSettled(requests);
  const failure = results.find(result => result.status === 'rejected');
  if (failure) throw failure.reason;
  return results.map(result => result.value);
}

async function prepare(shop, { listId, items, cart }) {
  if (cart.open_order_id !== null) throw new UserError('Revisa el pedido abierto en Mercadona antes de exportar.');
  const lines = new Map(cart.lines.map(({ product, quantity, sources }) =>
    [product.id, { product_id: product.id, quantity, sources }]));
  const groups = groupItems(items);
  const changes = [], skipped = [], covered = [];
  // Limitar las consultas en paralelo incluso con listas grandes.
  for (let i = 0; i < groups.length; i += 4) {
    const batch = groups.slice(i, i + 4);
    const results = await completeAll(batch.map(async item => {
      const current = lines.get(item.externalId)?.quantity ?? 0;
      return { item, current, reason: await checkProduct(shop, item, current) };
    }));
    for (const { item, current, reason } of results) {
      if (reason) {
        skipped.push({ ...item, reason });
      } else if (current >= item.quantity) {
        covered.push({ ...item, current });
      } else {
        changes.push({ ...item, current, add: item.quantity - current });
        lines.set(item.externalId, {
          product_id: item.externalId, quantity: item.quantity,
          sources: lines.get(item.externalId)?.sources ?? ['+CT'],
        });
      }
    }
  }
  return {
    listId, items, cart, changes, skipped, covered,
    payload: { id: cart.id, version: cart.version, lines: [...lines.values()] },
  };
}

function memoryPreviews() {
  let pending;
  return {
    take() {
      const previous = pending;
      pending = undefined;
      return previous;
    },
    save(preview) { pending = preview; },
  };
}

export function transfer(source, shop, now = Date.now, previews = memoryPreviews()) {
  let busy = false;

  async function exclusive(operation, id) {
    if (busy) throw new UserError('Ya hay una exportación en curso.');
    busy = true;
    try {
      // Consumir antes de cualquier envío, incluso si falla la comprobación.
      return await operation(await previews.take(id));
    } finally {
      busy = false;
    }
  }

  return {
    preview(listId) {
      return exclusive(async () => {
        const items = await source.items(listId);
        if (!items.length) throw new UserError('La lista no tiene artículos activos.');
        const plan = await prepare(shop, { listId, items, cart: await shop.cart() });
        const pending = plan.changes.length && previews.canWrite !== false ? { id: randomUUID(), expires: now() + 300_000, plan } : null;
        const review = pending && await previews.save(pending);
        return {
          ...review, listId, changes: plan.changes, skipped: plan.skipped, covered: plan.covered,
          previewId: pending?.id ?? null,
          expiresAt: pending ? new Date(pending.expires).toISOString() : null,
        };
      });
    },
    confirm(previewId) {
      return exclusive(async previous => {
        if (!previous || previous.id !== previewId || previous.expires <= now()) {
          throw new UserError('Vista previa caducada, sustituida o ya utilizada. Prepara otra.');
        }
        // Consultar las fichas primero para leer la versión del carrito justo antes del PUT.
        const plan = await prepare(shop, previous.plan);
        const [items, currentCart] = await completeAll([source.items(plan.listId), shop.cart()]);
        if (!isDeepStrictEqual(plan, previous.plan) || !isDeepStrictEqual(items, plan.items) ||
            !isDeepStrictEqual(currentCart, plan.cart) || previous.expires <= now()) {
          throw new UserError('Cambió la lista, el catálogo o el carrito, o caducó la vista previa. Prepara otra.');
        }
        await previews.verify?.();
        if (previous.expires <= now()) throw new UserError('Vista previa caducada. Prepara otra.');
        // El PUT sustituye todas las líneas. No reintentar si se pierde la respuesta.
        try {
          await shop.update(plan.payload);
          const cart = await shop.cart();
          const quantities = new Map(cart.lines.map(line => [line.product.id, line.quantity]));
          if (cart.id === plan.cart.id && quantities.size === plan.payload.lines.length &&
              plan.payload.lines.every(line => quantities.get(line.product_id) === line.quantity)) {
            return { listId: plan.listId, changes: plan.changes, skipped: plan.skipped, cart: describeCart(cart) };
          }
        } catch (error) {
          const detail = error instanceof UserError ? error.message + ' ' : '';
          throw new UserError(detail + 'Envío sin verificar. Revisa el carrito de Mercadona antes de repetir.');
        }
        throw new UserError('El carrito recibido difiere del previsto. Compruébalo en Mercadona antes de repetir.');
      }, previewId);
    },
  };
}
