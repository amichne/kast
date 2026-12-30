import assert from 'node:assert/strict';
import { existsSync, globSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { toHtml } from 'hast-util-to-html';
import { toHast } from 'mdast-util-to-hast';
import puppeteer from 'puppeteer-core';
import { remark } from 'remark';
import remarkFrontmatter from 'remark-frontmatter';
import remarkGfm from 'remark-gfm';
import remarkMath from 'remark-math';
import remarkMdx from 'remark-mdx';
import { visit } from 'unist-util-visit';

const docs = fileURLToPath(new URL('../../../docs/public/', import.meta.url));

// The Markdown extensions that Mintlify applies to a page.
const mdx = remark().use(remarkMdx).use(remarkGfm).use(remarkFrontmatter, ['yaml', 'toml']).use(remarkMath).freeze();

// Parse even the tables inside closed accordions. Render only the table nodes, without executing MDX.
function publicTables() {
  const tables = [];
  for (const file of globSync('**/*.mdx', { cwd: docs })) {
    const tree = mdx.parse(readFileSync(join(docs, file), 'utf8'));
    visit(tree, 'table', node => {
      tables.push({ source: `${file}:${node.position.start.line}`, html: toHtml(toHast(node)) });
    });
  }
  assert.ok(tables.length, 'No public documentation tables found');
  return tables;
}

// A narrow table can wrap commands at spaces or hyphens. At full width even flags stay intact.
function brokenWords(table) {
  const failures = [];
  const range = document.createRange();
  const walk = document.createTreeWalker(table, NodeFilter.SHOW_TEXT);
  for (let node; (node = walk.nextNode());) {
    const cell = node.parentElement.closest('th, td');
    if (!cell) continue;
    const bounds = cell.getBoundingClientRect();
    const pattern = innerWidth === 1440 && node.parentElement.closest('code') ? /\S+/g : /\w+(?:\.\w+)*/g;
    for (const match of node.data.matchAll(pattern)) {
      range.setStart(node, match.index);
      range.setEnd(node, match.index + match[0].length);
      const rects = [...range.getClientRects()];
      if (new Set(rects.map(rect => rect.top)).size !== 1 ||
          rects.some(rect => rect.left < bounds.left - 1 || rect.right > bounds.right + 1)) {
        failures.push(match[0]);
      }
    }
  }
  return failures;
}

test('public tables keep words and identifiers intact at desktop and phone widths', async t => {
  const tables = publicTables();
  const executablePath = process.env.PUPPETEER_EXECUTABLE_PATH ??
    ['/usr/bin/google-chrome', '/usr/bin/chromium'].find(existsSync);
  const browser = await puppeteer.launch(executablePath ? { executablePath } : { channel: 'chrome' });
  t.after(() => browser.close());
  const page = await browser.newPage();
  await page.setOfflineMode(true);

  // Model Maple's scrollable tables and its default break-word on inline code.
  await page.setContent(`<!doctype html><style>
    body { margin: 16px; max-width: var(--content-width); font: 14px sans-serif; }
    [data-table-wrapper] { overflow-x: auto; }
    table { width: 100%; }
    td { min-width: 150px; }
    code { word-break: break-word; }
  </style><main id="content">${tables.map(({ html }) =>
    `<div data-table-wrapper>${html}</div>`).join('')}</main>`);
  await page.addStyleTag({ path: join(docs, 'style.css') });
  const rendered = await page.$$('#content table');
  assert.equal(rendered.length, tables.length);
  for (const width of [1440, 390, 320]) {
    await page.setViewport({ width, height: 900 });
    const failures = [];
    for (const [index, table] of rendered.entries()) {
      const words = await table.evaluate(brokenWords);
      if (words.length) failures.push(`${tables[index].source} — ${words.join(', ')}`);
    }
    assert.equal(failures.length, 0, `Broken table words at ${width}px\n${failures.join('\n')}`);
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), width,
      'Wide tables must scroll inside their wrapper');
  }
});
