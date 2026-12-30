import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import puppeteer from 'puppeteer-core';

const root = fileURLToPath(new URL('../../../', import.meta.url));
const script = `${root}docs/public/results.js`;
const published = JSON.parse(readFileSync(`${root}docs/results.json`, 'utf8'));

const page = `<!doctype html><main>
  <p id="figure">Kast found <span data-result="lists.complete">1</span> lists.</p>
  <p id="version">Kast <span data-result="lists.kast">0.0.1</span></p>
  <p id="absent"><span data-result="lists.absent">kept</span></p>
  <span id="claim" data-result-claim="lists.wrong = 0">None was wrong.</span>
</main>`;

// Serve the results file, or a failure, at whatever address the script reads.
async function open(t, respond) {
  const executablePath = process.env.PUPPETEER_EXECUTABLE_PATH ??
    ['/usr/bin/google-chrome', '/usr/bin/chromium'].find(existsSync);
  const browser = await puppeteer.launch(executablePath ? { executablePath } : { channel: 'chrome' });
  t.after(() => browser.close());
  const tab = await browser.newPage();
  await tab.setRequestInterception(true);
  tab.requests = [];
  tab.on('request', request => {
    tab.requests.push(request.url());
    request.respond({ headers: { 'access-control-allow-origin': '*' }, ...respond() });
  });
  await tab.setContent(page);
  await tab.addScriptTag({ path: script });
  await tab.waitForNetworkIdle({ idleTime: 100 });
  return tab;
}

const text = (tab, id) => tab.$eval(`#${id}`, element => element.checkVisibility() ? element.innerText : null);

test('a page shows the published results and keeps a value whose key is missing', async t => {
  const tab = await open(t, () => ({ body: JSON.stringify(published) }));
  assert.deepEqual(tab.requests, ['https://raw.githubusercontent.com/amichne/kast/main/docs/results.json']);
  const { figures, kast } = published.runs.lists;
  assert.equal(await text(tab, 'figure'), `Kast found ${figures.complete.value.toLocaleString('en-US')} lists.`);
  assert.equal(await text(tab, 'version'), `Kast ${kast}`);
  assert.equal(await text(tab, 'absent'), 'kept');
  assert.equal(await text(tab, 'claim'), 'None was wrong.');

  // Mintlify swaps the page without a reload. The new page needs no second request.
  await tab.evaluate(() => {
    document.querySelector('main').innerHTML = '<p id="next"><span data-result="lists.complete">1</span></p>';
    window.dispatchEvent(new CustomEvent('mintlify:navigate'));
  });
  await tab.waitForFunction(() => document.querySelector('#next').innerText !== '1');
  assert.equal(tab.requests.length, 1);
});

test('a claim goes away when the results stop supporting it', async t => {
  const changed = structuredClone(published);
  changed.runs.lists.figures.wrong.value = 1;
  const tab = await open(t, () => ({ body: JSON.stringify(changed) }));
  assert.equal(await text(tab, 'claim'), null);
});

for (const [name, response] of Object.entries({
  'an HTTP failure': { status: 503 },
  'a file that is not JSON': { body: '<html>' },
  'a later format': { body: JSON.stringify({ format: 2 }) },
})) {
  test(`${name} leaves the page as it was built`, async t => {
    const tab = await open(t, () => response);
    assert.equal(await text(tab, 'figure'), 'Kast found 1 lists.');
    assert.equal(await text(tab, 'claim'), 'None was wrong.');
  });
}
