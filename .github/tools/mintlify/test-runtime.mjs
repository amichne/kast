import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { chmodSync, copyFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const root = fileURLToPath(new URL('.', import.meta.url));
const probe = fileURLToPath(new URL('fixtures/online-probe.mjs', import.meta.url));

function observe(mode) {
  const child = spawnSync(process.execPath, [probe, root, mode], {
    encoding: 'utf8', timeout: 10_000, maxBuffer: 16_384,
  });
  assert.ifError(child.error);
  assert.equal(child.status, 0, child.stderr + child.stdout);
  const observation = JSON.parse(child.stdout);
  assert.equal(observation.failure, null);
  assert.deepEqual(observation.violations, []);
  assert.ok(observation.udpOpened > 0);
  assert.equal(observation.udpClosed, observation.udpOpened);
  return observation;
}

test('network failures yield an offline result without a late retry crash', () => {
  const observation = observe('deny');
  assert.equal(observation.result, false);
  assert.ok(observation.lookups.length > 0);
});

test('reachable HTTP observations keep the online predicate successful', () => {
  const observation = observe('allow');
  assert.equal(observation.result, true);
  assert.ok(observation.fetches.length > 0);
});

// mint.sh resolves its executable from its own checkout, so the case copies it into a private tree
// with a stand-in `mint` that prints the one variable under test.
function launch(proxy) {
  const tree = mkdtempSync(join(tmpdir(), 'kast-mint-launcher-'));
  try {
    const tool = join(tree, '.github/tools/mintlify');
    mkdirSync(join(tool, 'node_modules/.bin'), { recursive: true });
    mkdirSync(join(tree, 'docs/public'), { recursive: true });
    copyFileSync(fileURLToPath(new URL('mint.sh', import.meta.url)), join(tool, 'mint.sh'));
    writeFileSync(join(tool, 'node_modules/.bin/mint'),
      '#!/bin/sh\nprintf "%s|%s\\n" "${NODE_USE_ENV_PROXY-unset}" "$*"\n');
    chmodSync(join(tool, 'node_modules/.bin/mint'), 0o755);
    const environment = { PATH: process.env.PATH };
    if (proxy !== undefined) environment[proxy.name] = proxy.value;
    const child = spawnSync('/bin/bash', [join(tool, 'mint.sh'), 'validate'], {
      encoding: 'utf8', timeout: 10_000, env: environment,
    });
    assert.ifError(child.error);
    assert.equal(child.status, 0, child.stderr);
    return child.stdout;
  } finally {
    rmSync(tree, { recursive: true, force: true });
  }
}

test('a configured HTTPS proxy reaches the Mintlify process through Node', () => {
  assert.equal(launch({ name: 'HTTPS_PROXY', value: 'http://127.0.0.1:9' }), '1|validate\n');
  assert.equal(launch({ name: 'https_proxy', value: 'http://127.0.0.1:9' }), '1|validate\n');
});

test('without a proxy the Mintlify process keeps direct connections', () => {
  assert.equal(launch(undefined), 'unset|validate\n');
  assert.equal(launch({ name: 'HTTPS_PROXY', value: '' }), 'unset|validate\n');
});
