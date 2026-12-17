// Renders the figures of the public overview page into docs/public/images/value.
// Run it through `mise run generated --write overview-figures`; never edit an output SVG.
//
// Code in the figures is highlighted with Shiki and the Pierre light and dark themes
// (@pierre/theme, Apache-2.0). Each SVG follows the reader's light or dark setting.
// The output depends only on this file and the pinned packages in package-lock.json.

import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { createHighlighter } from 'shiki';

const require = createRequire(import.meta.url);
const OUTPUT = fileURLToPath(new URL('../../../public/images/value/', import.meta.url));
mkdirSync(OUTPUT, { recursive: true });

function pierreTheme(name) {
  const theme = JSON.parse(readFileSync(require.resolve(`@pierre/theme/themes/${name}.json`), 'utf8'));
  return { ...theme, name };
}

const highlighter = await createHighlighter({
  themes: [pierreTheme('pierre-light'), pierreTheme('pierre-dark')],
  langs: ['kotlin', 'java'],
});

const STYLE = `<style>
  text { font-family: ui-sans-serif, -apple-system, "Segoe UI", Helvetica, Arial, sans-serif; fill: #1B1C1A; }
  .mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
  .card { fill: #FFFFFF; stroke: #E4E4DF; }
  .mut { fill: #6B6D66; }
  .acc { fill: #3154C7; }
  .acc-s { stroke: #3154C7; }
  .acc-soft { fill: #EEF2FF; }
  .warn { fill: #B45309; }
  .warn-s { stroke: #B45309; }
  .warn-soft { fill: #FDF3E7; }
  .bad { fill: #B91C1C; }
  .bad-s { stroke: #B91C1C; }
  .bad-soft { fill: #FDECEC; }
  .off { fill: #C9CAC4; }
  .off-s { stroke: #C9CAC4; }
  .line-s { stroke: #9C9E96; }
  .panel { fill: #F6F6F3; }
  @media (prefers-color-scheme: dark) {
    text { fill: #ECECE8; }
    .card { fill: #1F201E; stroke: #34352F; }
    .mut { fill: #A3A59C; }
    .acc { fill: #8FA7FF; }
    .acc-s { stroke: #8FA7FF; }
    .acc-soft { fill: #232A45; }
    .warn { fill: #F0A35E; }
    .warn-s { stroke: #F0A35E; }
    .warn-soft { fill: #3A2A1A; }
    .bad { fill: #F87171; }
    .bad-s { stroke: #F87171; }
    .bad-soft { fill: #3D1F1F; }
    .off { fill: #4A4B46; }
    .off-s { stroke: #4A4B46; }
    .line-s { stroke: #6B6D66; }
    .panel { fill: #262724; }
  }
</style>`;

// --- Drawing primitives -------------------------------------------------------------------------

const escape = (text) => text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;');

function text(x, y, content, { cls = '', size = 14, anchor = 'start', weight } = {}) {
  const weightAttribute = weight ? ` font-weight="${weight}"` : '';
  const classAttribute = cls ? ` class="${cls}"` : '';
  return `<text x="${x}" y="${y}" font-size="${size}" text-anchor="${anchor}"${classAttribute}${weightAttribute} `
    + `xml:space="preserve" style="white-space:pre">${escape(content)}</text>\n`;
}

function check(x, y) {
  return `<circle cx="${x}" cy="${y}" r="8" class="acc"/>`
    + `<path d="M${x - 4} ${y} l3 3 l5 -6" fill="none" stroke="#FFFFFF" stroke-width="2" `
    + 'stroke-linecap="round" stroke-linejoin="round"/>\n';
}

const rule = (y) => `<line x1="30" y1="${y}" x2="930" y2="${y}" class="line-s" stroke-opacity="0.35"/>\n`;

// One figure. Each distinct pair of light and dark token colors gets one class.
class Figure {
  #body = '';
  #colors = new Map();

  add(...parts) {
    this.#body += parts.join('');
  }

  // Highlighted code: `language` is `kotlin` or `java`. Returns one <text> element per source line.
  code(x, y, language, source, { size = 12.5, anchor = 'start', weight, lineHeight = 20 } = {}) {
    const lines = highlighter.codeToTokensWithThemes(source, {
      lang: language,
      themes: { light: 'pierre-light', dark: 'pierre-dark' },
    });
    const weightAttribute = weight ? ` font-weight="${weight}"` : '';
    return lines.map((tokens, index) => {
      const spans = tokens.map((token) => {
        const { light, dark } = token.variants;
        const italic = (light.fontStyle ?? 0) & 1 ? ' font-style="italic"' : '';
        const bold = (light.fontStyle ?? 0) & 2 ? ' font-weight="700"' : '';
        return `<tspan class="${this.#colorClass(light.color, dark.color)}"${italic}${bold}>${escape(token.content)}</tspan>`;
      }).join('');
      return `<text x="${x}" y="${y + index * lineHeight}" font-size="${size}" text-anchor="${anchor}" class="mono"`
        + `${weightAttribute} xml:space="preserve" style="white-space:pre">${spans}</text>\n`;
    }).join('');
  }

  #colorClass(light, dark) {
    const key = `${light.toLowerCase()} ${dark.toLowerCase()}`;
    if (!this.#colors.has(key)) {
      this.#colors.set(key, { name: `c${this.#colors.size}`, light, dark });
    }
    return this.#colors.get(key).name;
  }

  write(file, { width, height, title, description }) {
    const colors = [...this.#colors.values()];
    const codeStyle = colors.length === 0 ? '' : '<style>\n'
      + colors.map(({ name, light }) => `  .${name} { fill: ${light}; }\n`).join('')
      + '  @media (prefers-color-scheme: dark) {\n'
      + colors.map(({ name, dark }) => `    .${name} { fill: ${dark}; }\n`).join('')
      + '  }\n</style>\n';
    writeFileSync(OUTPUT + file,
      `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}" viewBox="0 0 ${width} ${height}" `
      + 'role="img" aria-labelledby="t d">\n'
      + `<title id="t">${escape(title)}</title>\n<desc id="d">${escape(description)}</desc>\n${STYLE}\n${codeStyle}`
      + `<rect class="card" x="0.5" y="0.5" width="${width - 1}" height="${height - 1}" rx="14"/>\n`
      + `${this.#body}</svg>\n`);
  }
}

// --- 1. Subtract one exact set from another -----------------------------------------------------

function setAlgebra() {
  const figure = new Figure();
  const names = ['submit', 'cancel', 'quote', 'refund', 'ship', 'reprice', 'track', 'archive', 'resume'];
  const untested = new Set(['cancel', 'refund', 'reprice']);
  const panel = (x, label, sublabel, members, highlighted, foot) => {
    figure.add(
      text(x + 130, 58, label, { size: 15, anchor: 'middle', weight: 600 }),
      text(x + 130, 77, sublabel, { cls: 'mut', size: 12, anchor: 'middle' }),
      `<rect x="${x}" y="94" width="260" height="190" rx="22" fill="none" class="acc-s" stroke-width="2"/>\n`,
    );
    names.forEach((name, index) => {
      if (!members.has(name)) return;
      const cx = x + 52 + (index % 3) * 78;
      const cy = 128 + Math.floor(index / 3) * 58;
      figure.add(highlighted
        ? `<circle cx="${cx}" cy="${cy}" r="13" class="acc-soft"/><circle cx="${cx}" cy="${cy}" r="7" class="acc"/>\n`
          + text(cx, cy + 28, `${name}()`, { cls: 'mono', size: 12, anchor: 'middle', weight: 600 })
        : `<circle cx="${cx}" cy="${cy}" r="7" class="acc"/>\n`
          + text(cx, cy + 26, `${name}()`, { cls: 'mono mut', size: 11, anchor: 'middle' }));
    });
    figure.add(check(x + 92, 310), text(x + 106, 315, foot, { size: 13 }));
  };
  const all = new Set(names);
  panel(30, 'Public functions', 'in orders/, production code', all, false, '9 · complete');
  figure.add(text(320, 200, '−', { size: 40, anchor: 'middle', weight: 300 }));
  panel(350, 'Functions a test calls', 'directly, from test code', new Set(names.filter((name) => !untested.has(name))),
    false, '6 · complete');
  figure.add(text(640, 200, '=', { size: 40, anchor: 'middle', weight: 300 }));
  panel(670, 'Public functions', 'that no test calls', untested, true, '3 · complete');
  figure.add(
    rule(345),
    text(30, 372, 'Both sides are exact and complete, so the difference is exact too. One command; one answer you can act on.',
      { cls: 'mut', size: 13 }),
    text(30, 394, 'Text search cannot subtract. In a list of matches, a missed use and a false match look the same.',
      { cls: 'mut', size: 13 }),
  );
  figure.write('set-algebra.svg', {
    width: 960, height: 416,
    title: 'Subtract one exact set from another',
    description: 'Nine public functions in orders, minus six functions that tests call, gives three public functions '
      + 'that no test calls: cancel, refund and reprice. Each set is marked complete.',
  });
}

// --- 2. A match list compared with an exact set -------------------------------------------------

function exactVersusGuess() {
  const figure = new Figure();
  const left = 30;
  const right = 495;
  const width = 435;
  const marker = (x, y, shape, cls) => shape === 'dot'
    ? `<circle cx="${x + 24}" cy="${y - 4}" r="6" class="${cls}"/>\n`
    : `<rect x="${x + 18}" y="${y - 10}" width="12" height="12" rx="2" class="${cls}"/>\n`;
  const row = (x, y, location, language, source, note, noteClass = 'mut', noteWeight = undefined) => figure.add(
    text(x + 42, y, location, { cls: 'mono mut', size: 12 }),
    figure.code(x + 170, y, language, source),
    text(x + width - 16, y, note, { cls: noteClass, size: 12, anchor: 'end', weight: noteWeight }),
  );
  figure.add(
    text(left, 46, 'Text search for getTotal', { size: 16, weight: 600 }),
    text(left, 66, 'lines that contain the word', { cls: 'mut', size: 12 }),
    text(right, 46, 'Kast for Order.getTotal()', { size: 16, weight: 600 }),
    text(right, 66, 'uses that the compiler resolves to that method', { cls: 'mut', size: 12 }),
    `<rect x="${left}" y="84" width="${width}" height="212" rx="20" fill="none" class="warn-s" stroke-width="2" `
    + 'stroke-dasharray="6 6"/>\n',
  );
  const matches = [
    ['acc', 'dot', 'Billing.java:40', 'java', 'order.getTotal()', 'a use'],
    ['acc', 'dot', 'Report.java:12', 'java', 'o.getTotal()', 'a use'],
    ['warn', 'square', 'Order.java:8', 'java', '// getTotal is cached', 'a comment'],
    ['warn', 'square', 'Labels.kt:31', 'kotlin', '"getTotal"', 'a string'],
    ['off', 'dot', 'Invoice.java:22', 'java', 'invoice.getTotal()', 'another method'],
  ];
  matches.forEach(([cls, shape, location, language, source, note], index) => {
    const y = 118 + index * 34;
    figure.add(marker(left, y, shape, cls));
    row(left, y, location, language, source, note);
  });
  figure.add(`<circle cx="${left + 24}" cy="318" r="6" fill="none" class="bad-s" stroke-width="2"/>\n`);
  row(left, 322, 'Cart.kt:17', 'kotlin', 'order.total', 'missed', 'bad', 600);
  figure.add(
    text(left, 348, 'Kotlin calls the Java getter as a property. The word never appears.', { cls: 'mut', size: 12 }),
    `<rect x="${right}" y="84" width="${width}" height="148" rx="20" fill="none" class="acc-s" stroke-width="2"/>\n`,
  );
  const uses = [
    ['Billing.java:40', 'java', 'order.getTotal()', 'Java'],
    ['Report.java:12', 'java', 'o.getTotal()', 'Java'],
    ['Cart.kt:17', 'kotlin', 'order.total', 'Kotlin property syntax'],
  ];
  uses.forEach(([location, language, source, note], index) => {
    const y = 118 + index * 34;
    figure.add(marker(right, y, 'dot', 'acc'));
    row(right, y, location, language, source, note);
  });
  figure.add(
    check(right + 24, 214),
    text(right + 40, 219, '3 uses · complete', { size: 13, weight: 600 }),
    text(right, 262, 'Listed apart as text matches: Order.java:8, Labels.kt:31.', { cls: 'mut', size: 12.5 }),
    text(right, 284, 'Invoice.getTotal() is another declaration, with its own list.', { cls: 'mut', size: 12.5 }),
    rule(372),
    text(30, 398, 'A match list has no edge: you cannot tell what is missing. An exact set has one, so you can trust it '
      + 'when it is empty.', { cls: 'mut', size: 13 }),
  );
  figure.write('exact-vs-guess.svg', {
    width: 960, height: 420,
    title: 'A text match list compared with an exact set of uses',
    description: 'Text search for getTotal finds two uses, a comment, a string and a different method, and misses a '
      + 'Kotlin property access. Kast lists exactly the three uses of Order.getTotal, including the Kotlin property '
      + 'access, and marks the answer complete.',
  });
}

// --- 3. The three kinds of answer ---------------------------------------------------------------

function threeAnswers() {
  const figure = new Figure();
  const width = 270;
  const box = (x) => `<rect x="${x}" y="30" width="${width}" height="150" rx="22" fill="none" class="acc-s" `
    + 'stroke-width="2"/>\n';
  const dots = (x, points) => points.map(([dx, dy]) => `<circle cx="${x + dx}" cy="${10 + dy}" r="7" class="acc"/>\n`);
  const caption = (x, head, first, second) => figure.add(
    text(x, 214, head, { size: 15, weight: 600 }),
    text(x, 236, first, { cls: 'mut', size: 12.5 }),
    text(x, 255, second, { cls: 'mut', size: 12.5 }),
  );
  figure.add(box(30), ...dots(30, [[70, 75], [140, 95], [205, 70], [110, 140], [190, 140]]), check(30 + width - 26, 160));
  caption(30, 'Exactly these', 'Complete, with rows.', 'Claim: these, and no others, in this scope.');
  figure.add(box(345), text(345 + width / 2, 118, '∅', { cls: 'acc', size: 40, anchor: 'middle', weight: 300 }),
    check(345 + width - 26, 160));
  caption(345, 'None', 'Complete and empty.', 'Claim: none exist in this scope. A proof.');
  const x = 660;
  figure.add(
    `<path d="M${x + 150} 30 H${x + 22} a22 22 0 0 0 -22 22 V158 a22 22 0 0 0 22 22 H${x + 248} `
    + 'a22 22 0 0 0 22 -22 V96" fill="none" class="acc-s" stroke-width="2" stroke-dasharray="6 6"/>\n',
    ...dots(x, [[60, 70], [130, 95], [80, 135]]),
    `<rect x="${x + 150}" y="44" width="112" height="24" rx="12" class="warn-soft"/>`,
    text(x + 206, 60, 'stopped: reason', { cls: 'warn', size: 11.5, anchor: 'middle', weight: 600 }),
  );
  caption(x, 'At least these', 'Not complete. It names why.', 'Claim: at least these. Never absence.');
  figure.write('three-answers.svg', {
    width: 960, height: 280,
    title: 'The three kinds of Kast answer',
    description: 'A complete answer with rows means exactly these. A complete empty answer proves that none exist in '
      + 'the scope. An answer that is not complete means at least these, and it names why it stopped.',
  });
}

// --- 4. Uses that a diff does not show ----------------------------------------------------------

function diffReview() {
  const figure = new Figure();
  const left = 30;
  const right = 500;
  const width = 430;
  figure.add(
    text(left, 46, 'Your diff', { size: 16, weight: 600 }),
    text(left, 66, 'swaps two parameters of the same type, and updates the calls it finds', { cls: 'mut', size: 12 }),
    `<rect x="${left}" y="84" width="${width}" height="250" rx="12" class="panel"/>\n`,
  );
  const hunks = [
    ['Payments.kt', 'fun transfer(from: Account, to: Account)', 'fun transfer(to: Account, from: Account)'],
    ['Payouts.kt', 'transfer(treasury, seller)', 'transfer(seller, treasury)'],
    ['Refunds.kt', 'transfer(shop, buyer)', 'transfer(buyer, shop)'],
  ];
  let y = 110;
  for (const [file, removed, added] of hunks) {
    y += 6;
    figure.add(text(left + 16, y, file, { cls: 'mono mut', size: 12, weight: 600 }));
    y += 24;
    for (const [sign, background, signClass, source] of [['-', 'bad-soft', 'bad', removed], ['+', 'acc-soft', 'acc', added]]) {
      figure.add(
        `<rect x="${left + 8}" y="${y - 15}" width="${width - 16}" height="21" rx="4" class="${background}"/>`,
        text(left + 16, y, sign, { cls: `mono ${signClass}`, size: 12.5 }),
        figure.code(left + 34, y, 'kotlin', source),
      );
      y += 24;
    }
  }
  figure.add(
    text(left, 360, 'It compiles. The tests you changed pass.', { cls: 'mut', size: 12.5 }),
    text(right, 46, 'kast affected --base main', { cls: 'mono', size: 15, weight: 600 }),
    text(right, 66, 'uses of what the diff changed, that the diff does not edit', { cls: 'mut', size: 12 }),
    `<rect x="${right}" y="84" width="${width}" height="250" rx="12" fill="none" class="acc-s" stroke-width="2"/>\n`,
    text(right + 20, 116, 'transfer', { cls: 'mono', size: 13, weight: 600 }),
    text(right + 92, 116, 'function in Payments.kt', { cls: 'mut', size: 12.5 }),
    text(right + 20, 140, '2 uses inside the diff', { cls: 'mut', size: 12.5 }),
    text(right + 20, 172, 'Uses the diff does not edit:', { size: 13, weight: 600 }),
    `<rect x="${right + 12}" y="184" width="${width - 24}" height="30" rx="6" class="bad-soft"/>\n`,
    text(right + 24, 204, 'Settlement.kt:118', { cls: 'mono', size: 12.5, weight: 600 }),
    text(right + 178, 204, 'production', { cls: 'mut', size: 12 }),
    text(right + width - 24, 204, 'still old order', { cls: 'bad', size: 12, anchor: 'end', weight: 600 }),
    text(right + 24, 238, 'TransferTest.kt:40', { cls: 'mono', size: 12.5 }),
    text(right + 178, 238, 'test', { cls: 'mut', size: 12 }),
    `<line x1="${right + 20}" y1="262" x2="${right + width - 20}" y2="262" class="line-s" stroke-opacity="0.35"/>\n`,
    text(right + 20, 288, 'Check every use listed above against the diff.', { cls: 'mut', size: 12.5 }),
    check(right + 28, 314),
    text(right + 44, 319, 'complete', { size: 13, weight: 600 }),
    text(right, 360, 'Settlement.kt still compiles. It now moves money the wrong way.', { cls: 'bad', size: 12.5, weight: 600 }),
    rule(384),
    text(30, 410, 'Kast does not judge the call. It shows you the use that nobody looked at, and says the list is complete.',
      { cls: 'mut', size: 13 }),
  );
  figure.write('diff-review.svg', {
    width: 960, height: 432,
    title: 'Uses that a diff does not show',
    description: 'A diff swaps the two Account parameters of transfer and updates the calls in Payouts.kt and '
      + 'Refunds.kt. kast affected lists the uses the diff does not edit: Settlement.kt line 118 in production code, '
      + 'which still compiles with the old argument order, and a test. The list is complete.',
  });
}

// --- 5. Who calls a function inside a stored lambda ---------------------------------------------

function lambdaCallers() {
  const figure = new Figure();
  const source = [
    'class Steps {',
    '  fun step(block: () -> Unit) {',
    '    blocks += block',
    '  }',
    '  fun run() = blocks.forEach { it() }',
    '}',
    '',
    'fun register(steps: Steps) {',
    '  steps.step { target() }',
    '}',
  ].join('\n');
  figure.add(
    text(30, 46, 'Who calls target()?', { size: 16, weight: 600 }),
    text(30, 66, 'a lambda that one function creates and another runs later', { cls: 'mut', size: 12 }),
    '<rect x="30" y="84" width="400" height="228" rx="12" class="panel"/>\n',
    figure.code(48, 112, 'kotlin', source),
  );
  const x = 490;
  const node = (y, label, background = 'panel') => figure.add(
    `<rect x="${x}" y="${y}" width="170" height="36" rx="10" class="${background}"/>`,
    figure.code(x + 85, y + 23, 'kotlin', label, { anchor: 'middle', weight: 600 }),
  );
  const arrow = (top, bottom, label) => figure.add(
    `<line x1="${x + 85}" y1="${top}" x2="${x + 85}" y2="${bottom - 6}" class="line-s" stroke-width="1.6"/>`,
    `<path d="M${x + 80} ${bottom - 8} L${x + 85} ${bottom} L${x + 90} ${bottom - 8}" fill="none" class="line-s" `
    + 'stroke-width="1.6"/>',
    text(x + 97, (top + bottom) / 2 + 4, label, { cls: 'mut', size: 12 }),
  );
  node(84, 'register()');
  arrow(120, 154, 'creates the lambda, and hands it to step()');
  node(154, '{ target() }', 'acc-soft');
  arrow(190, 224, 'step() stores it.  Later, run() invokes it.');
  node(224, 'Steps.run()');
  arrow(260, 294, 'runs target()');
  node(294, 'target()');
  figure.add(
    rule(352),
    text(30, 384, 'Find usages', { size: 13.5, weight: 600 }),
    text(150, 384, 'register — it holds the text of the call.', { cls: 'mut', size: 13 }),
    text(30, 412, 'Kast', { cls: 'acc', size: 13.5, weight: 600 }),
    text(150, 412, 'Steps.run — the code that runs it, from a pack rule that you write and Kast checks.', { size: 13 }),
    text(150, 434, 'Without the rule: no caller row, and the call is counted as not attributed. Never register.',
      { cls: 'mut', size: 13 }),
  );
  figure.write('lambda-callers.svg', {
    width: 960, height: 458,
    title: 'Who calls a function inside a stored lambda',
    description: 'register creates a lambda that calls target and passes it to Steps.step, which stores it. Later '
      + 'Steps.run invokes it. Find usages names register as the caller. Kast names Steps.run when a checked pack rule '
      + 'declares it, and otherwise reports that the caller is not proven.',
  });
}

// --- 6. Follow one value ------------------------------------------------------------------------

function valueFlow() {
  const figure = new Figure();
  const steps = [
    ['loadCustomer()', 'acc-soft'],
    ['val customer', 'panel'],
    ['render(customer)', 'panel'],
    ['customer.email', 'panel'],
    ['Transport.send(to)', 'bad-soft'],
  ];
  const transfers = ['returns', 'argument', 'property read', 'argument'];
  const width = 150;
  const gap = 37.5;
  const y = 110;
  figure.add(
    text(30, 46, 'Where does the customer go?', { size: 16, weight: 600 }),
    text(30, 66, 'one value, followed from where it is made through the code that receives it', { cls: 'mut', size: 12 }),
  );
  steps.forEach(([label, background], index) => {
    const x = 30 + index * (width + gap);
    figure.add(
      `<rect x="${x}" y="${y}" width="${width}" height="44" rx="12" class="${background}"/>`,
      figure.code(x + width / 2, y + 27, 'kotlin', label, { anchor: 'middle', weight: 600 }),
    );
    if (index < transfers.length) {
      const next = x + width + gap;
      figure.add(
        `<line x1="${x + width + 4}" y1="${y + 22}" x2="${next - 6}" y2="${y + 22}" class="line-s" stroke-width="1.6"/>`,
        `<path d="M${next - 9} ${y + 17} L${next - 3} ${y + 22} L${next - 9} ${y + 27}" fill="none" class="line-s" `
        + 'stroke-width="1.6"/>',
        text(x + width + gap / 2, y - 8, transfers[index], { cls: 'mut', size: 11.5, anchor: 'middle' }),
      );
    }
  });
  const stop = 30 + 4 * (width + gap) + width / 2;
  figure.add(
    `<line x1="${stop}" y1="158" x2="${stop}" y2="186" class="bad-s" stroke-width="1.6"/>\n`,
    text(930, 206, 'The path stops here, and says why:', { cls: 'bad', size: 12.5, anchor: 'end', weight: 600 }),
    text(930, 226, 'UNRESOLVED_FLOW:EXTERNAL_CALL', { cls: 'mono bad', size: 12, anchor: 'end' }),
    rule(262),
    text(30, 288, 'Each step is one the compiler resolves: a return, an argument, a property read.', { cls: 'mut', size: 13 }),
    text(30, 310, 'Where Kast cannot resolve the next step, it stops and names the stop. It does not guess past it.',
      { cls: 'mut', size: 13 }),
  );
  figure.write('value-flow.svg', {
    width: 960, height: 334,
    title: 'Follow one value through the code',
    description: 'The value returned by loadCustomer goes to val customer, is passed to render, is read as '
      + 'customer.email, and is passed to Transport.send. The path stops at Transport.send with the reason '
      + 'UNRESOLVED_FLOW:EXTERNAL_CALL.',
  });
}

setAlgebra();
exactVersusGuess();
threeAnswers();
diffReview();
lambdaCallers();
valueFlow();
highlighter.dispose();
