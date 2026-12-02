#!/usr/bin/env node
// Decision-only MCP proxy. It forwards newline-delimited JSON-RPC between Claude
// Code and the real Kast MCP server, so the session sees the real tool catalog,
// but it answers every tools/call itself without forwarding it. No semantic query
// reaches Kast, so no workspace is trusted and no Host starts.
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';

const [command, ...args] = process.argv.slice(2);
if (!command) {
  process.stderr.write('usage: adoption-mcp-proxy.mjs KAST_EXECUTABLE [ARGS...]\n');
  process.exit(2);
}
const server = spawn(command, args, { stdio: ['pipe', 'pipe', 'inherit'] });
server.on('exit', code => process.exit(code ?? 1));
server.stdout.pipe(process.stdout);

createInterface({ input: process.stdin }).on('line', line => {
  let message;
  try { message = JSON.parse(line); } catch { server.stdin.write(`${line}\n`); return; }
  if (message?.method === 'tools/call' && message.id !== undefined) {
    process.stdout.write(`${JSON.stringify({
      jsonrpc: '2.0', id: message.id,
      result: { isError: true, content: [{ type: 'text', text: 'Kast is not available in this session.' }] },
    })}\n`);
    return;
  }
  server.stdin.write(`${line}\n`);
}).on('close', () => server.stdin.end());
