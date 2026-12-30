import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { chmodSync, copyFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const mint = fileURLToPath(new URL('node_modules/.bin/mint', import.meta.url));
const denyNetwork = new URL('fixtures/deny-network.mjs', import.meta.url).href;

// Validate a one-page site in its own home directory, with each network request denied.
function validateOffline(page) {
  const tree = mkdtempSync(join(tmpdir(), 'kast-mint-offline-'));
  try {
    const site = join(tree, 'site');
    mkdirSync(site);
    writeFileSync(join(site, 'docs.json'), JSON.stringify({
      theme: 'maple', name: 'Offline', colors: { primary: '#000000' }, navigation: { pages: ['index'] },
    }));
    writeFileSync(join(site, 'index.mdx'), page);
    const child = spawnSync(process.execPath, [mint, 'validate'], {
      cwd: site, encoding: 'utf8', timeout: 60_000, maxBuffer: 1_048_576,
      env: {
        PATH: process.env.PATH, HOME: tree,
        NODE_OPTIONS: `--import=${denyNetwork}`, MINTLIFY_TELEMETRY_DISABLED: '1',
      },
    });
    assert.ifError(child.error);
    return { status: child.status, output: child.stdout + child.stderr };
  } finally {
    rmSync(tree, { recursive: true, force: true });
  }
}

test('validation of a correct page passes without a network', () => {
  const { status, output } = validateOffline('---\ntitle: "Offline"\n---\n\nA correct page.\n');
  assert.equal(status, 0, output);
  assert.match(output, /validation passed/);
});

test('validation of a broken page fails without a network', () => {
  const { status, output } = validateOffline('---\ntitle: "Offline"\n---\n\n<Card title="Open">\n');
  assert.equal(status, 1, output);
  assert.match(output, /Expected a closing tag for `<Card>`/);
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
