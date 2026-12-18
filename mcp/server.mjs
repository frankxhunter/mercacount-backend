import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js';
import { clients, message } from './config.mjs';
import { createServer } from './mcp.mjs';

try {
  await createServer(clients()).connect(new StdioServerTransport());
} catch (error) {
  console.error(message(error));
  process.exitCode = 1;
}
