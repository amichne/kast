// Preload for the Mintlify process and its children: each HTTP request and DNS lookup fails.
// A `data:` URL needs no network, and the renderer loads its WebAssembly from one.
import dns from 'node:dns';
import { syncBuiltinESMExports } from 'node:module';

const fetchLocal = globalThis.fetch;
globalThis.fetch = async (input, options) => {
  const url = typeof input === 'string' ? input : input.url ?? input.href;
  if (url.startsWith('data:')) return fetchLocal(input, options);
  throw new TypeError('fetch failed: the test denies network access');
};

dns.lookup = (hostname, options, callback) => {
  const done = typeof options === 'function' ? options : callback;
  queueMicrotask(() => done(Object.assign(new Error('The test denies DNS'), {
    code: 'ENOTFOUND', syscall: 'getaddrinfo', hostname,
  })));
};
syncBuiltinESMExports();
