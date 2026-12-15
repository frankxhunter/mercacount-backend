import { clients, message } from './config.mjs';

try {
  const { source, shop } = clients();
  for (const [label, read] of [
    [source.origin, async () => (await source.lists()).length + ' listas'],
    ['https://tienda.mercadona.es', async () => (await shop.cart()).lines.length + ' referencias en el carrito'],
  ]) {
    try {
      console.log(label, '—', await read());
    } catch (error) {
      console.error(label, '—', message(error));
      process.exitCode = 1;
    }
  }
} catch (error) {
  console.error(message(error));
  process.exitCode = 1;
}
