// Cada objeto tiene una clave distinta. La etiqueta GCM vincula también el registro
// a su finalidad para impedir intercambiar una sesión por otra.
const encoder = new TextEncoder();
const decoder = new TextDecoder();

export async function vault(ctx, master) {
  const root = await crypto.subtle.importKey('raw', Buffer.from(master, 'hex'), 'HKDF', false, ['deriveKey']);
  const key = await crypto.subtle.deriveKey({
    name: 'HKDF', hash: 'SHA-256', salt: encoder.encode(ctx.id.toString()),
    info: encoder.encode('mercacount-mcp/v1'),
  }, root, { name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);

  const params = (name, iv) => ({ name: 'AES-GCM', iv, additionalData: encoder.encode(name) });
  const storage = ctx.storage;
  async function get(name) {
    const record = await storage.get(name);
    if (!record) return;
    const data = await crypto.subtle.decrypt(params(name, record.iv), key, record.data);
    return JSON.parse(decoder.decode(data));
  }

  async function put(name, value) {
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const data = await crypto.subtle.encrypt(params(name, iv), key, encoder.encode(JSON.stringify(value)));
    await storage.put(name, { iv, data });
  }

  return {
    get, put,
    remove: name => storage.delete(name),
    previews: {
      async take() {
        const previous = await get('preview');
        if (previous) await storage.delete('preview');
        return previous;
      },
      save: value => put('preview', value),
    },
  };
}
