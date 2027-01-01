// Renders the figures of the public documentation into docs/public/images/value.
// Run it through `mise run generated --write overview-figures`; never edit an output SVG.
//
// Code in the figures is highlighted with Shiki and the Pierre light and dark themes
// (@pierre/theme, Apache-2.0). Each SVG follows the reader's light or dark setting.
// Each mark has one meaning. A green tick is proven. A red cross or strike line is wrong or missed.
// A red ring is a forgotten item. Yellow is open.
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
  text { font-family: Archivo, ui-sans-serif, -apple-system, "Segoe UI", Helvetica, Arial, sans-serif; fill: #14161A; }
  .mono { font-family: "JetBrains Mono", ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
  .pen { font-family: "Roboto Slab", Rockwell, "Rockwell Nova", Georgia, serif; }
  .card { fill: #FEFEFC; stroke: #14161A; stroke-width: 2; }
  .mut { fill: #474C56; }
  .ok { fill: #0B7A34; }
  .no { fill: #D0142C; }
  .plain { fill: #FFFFFF; }
  .green { fill: #D6FCDC; }
  .yellow { fill: #FFF1A8; }
  .red { fill: #FFD9DD; }
  .ink-s, .ok-s, .no-s { fill: none; stroke: #14161A; stroke-linecap: round; stroke-linejoin: round; }
  .ok-s { stroke: #0B7A34; }
  .no-s { stroke: #D0142C; }
  @media (prefers-color-scheme: dark) {
    text { fill: #F1F3F5; }
    .card { fill: #1B1E24; stroke: #F1F3F5; }
    .mut { fill: #B4BAC5; }
    .ok { fill: #52F56C; }
    .no { fill: #FF6B78; }
    .plain { fill: #111317; }
    .green { fill: #17361F; }
    .yellow { fill: #453C10; }
    .red { fill: #4A1C24; }
    .ink-s { stroke: #F1F3F5; }
    .ok-s { stroke: #52F56C; }
    .no-s { stroke: #FF6B78; }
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

// --- Pen ----------------------------------------------------------------------------------------

// A mark 18 units wide, centered on a point. The paths use a grid of 100 units.
const placed = (x, y, paths) => `<g transform="translate(${x - 9} ${y - 9}) scale(.18)">${paths}</g>\n`;
const tick = (x, y) =>
  placed(x, y, '<path d="M10 56C20 62 30 76 37 90C48 56 66 28 93 9" class="ok-s" stroke-width="14"/>');
const cross = (x, y) =>
  placed(x, y, '<path d="M15 17C36 38 62 60 87 87M85 12C64 34 38 62 13 89" class="no-s" stroke-width="14"/>');
// Yellow and black in both color schemes.
const question = (x, y) => placed(x, y,
  '<path d="M50 3C80 1 98 22 97 51C96 80 76 98 48 97C20 96 2 77 3 48C4 22 23 4 50 3Z" fill="#FFE03D" stroke="#14161A" stroke-width="6"/>'
  + '<path d="M33 37C34 18 68 16 68 38C68 53 50 52 50 66M50 81L50 82" fill="none" stroke="#14161A" stroke-width="11" '
  + 'stroke-linecap="round" stroke-linejoin="round"/>');

const strike = (x, y, width) =>
  `<path d="M${x} ${y}C${x + width * 0.3} ${y - 4} ${x + width * 0.6} ${y + 3} ${x + width} ${y - 2}" class="no-s" stroke-width="2.5"/>\n`;
const ring = (x, y, width, height) => {
  const at = (dx, dy) => `${(x + width * dx).toFixed(1)} ${(y + height * dy).toFixed(1)}`;
  return `<path d="M${at(0.62, 0.06)}C${at(0.28, 0)} ${at(0.02, 0.18)} ${at(0.02, 0.5)}C${at(0.02, 0.82)} ${at(0.3, 0.98)} ${at(0.56, 0.96)}`
    + `C${at(0.84, 0.94)} ${at(0.98, 0.74)} ${at(0.97, 0.46)}C${at(0.96, 0.2)} ${at(0.74, 0.03)} ${at(0.38, 0.08)}" class="no-s" stroke-width="2.5"/>\n`;
};

// The outline of a rectangle as a person draws it. The same rectangle always gets the same line.
function penOutline(x, y, width, height, corner = 9) {
  const points = [];
  const side = (x1, y1, x2, y2, normalX, normalY) => {
    const length = Math.hypot(x2 - x1, y2 - y1);
    const steps = Math.max(2, Math.round(length / 14));
    for (let step = 0; step <= steps; step += 1) {
      const along = step / steps;
      const offset = Math.sin(Math.PI * along) * Math.sin((along * length) / 21 + x1 * 0.7 + y1 * 1.3);
      points.push([x1 + (x2 - x1) * along + normalX * offset, y1 + (y2 - y1) * along + normalY * offset]);
    }
  };
  const right = x + width;
  const bottom = y + height;
  side(x + corner, y, right - corner, y, 0, 1);
  side(right, y + corner, right, bottom - corner, 1, 0);
  side(right - corner, bottom, x + corner, bottom, 0, 1);
  side(x, bottom - corner, x, y + corner, 1, 0);
  const middle = ([ax, ay], [bx, by]) => `${((ax + bx) / 2).toFixed(1)} ${((ay + by) / 2).toFixed(1)}`;
  const curves = points.map((point, index) =>
    `Q${point.map((value) => value.toFixed(1)).join(' ')} ${middle(point, points[(index + 1) % points.length])}`);
  return `M${middle(points.at(-1), points[0])}${curves.join('')}Z`;
}

const centered = { anchor: 'middle', size: 15, weight: 600 };
const lettering = { cls: 'pen', size: 16, weight: 700 };
// A paper note has no outline. A panel has a pen outline.
const note = (x, y, width, height, paper) =>
  `<rect x="${x}" y="${y}" width="${width}" height="${height}" rx="3" class="${paper}"/>\n`;
const panel = (x, y, width, height, paper = 'plain', { dashed = false } = {}) => {
  const outline = penOutline(x, y, width, height);
  const dashes = dashed ? ' stroke-dasharray="7 6"' : '';
  return `<path d="${outline}" class="${paper}"/><path d="${outline}" class="ink-s" stroke-width="2"${dashes}/>\n`;
};
const down = (x, y) =>
  `<path d="M${x} ${y}c1 5 -1 10 0 15m-5 -6c2 2 4 4 5 6c1 -2 3 -4 5 -6" class="ok-s" stroke-width="2.5"/>\n`;

// One figure. Each distinct pair of light and dark token colors gets one class.
class Figure {
  #body = '';
  #colors = new Map();

  add(...parts) {
    this.#body += parts.join('');
  }

  // Highlighted code: `language` is `kotlin` or `java`. Returns one <text> element per source line.
  code(x, y, language, source, { size = 15, anchor = 'start', weight, lineHeight = 20 } = {}) {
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

  write(file, { height, title, description }) {
    const width = 504;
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
      + `<rect class="card" x="1" y="1" width="${width - 2}" height="${height - 2}" rx="10"/>\n`
      + `${this.#body}</svg>\n`);
  }
}

// Keep each function in the same grid position through the subtraction.
function setAlgebra() {
  const figure = new Figure();
  const all = ['submit', 'cancel', 'quote', 'refund', 'ship', 'reprice', 'track', 'archive', 'resume'];
  const called = ['submit', 'quote', 'ship', 'track', 'archive', 'resume'];
  const remaining = all.filter(name => !called.includes(name));
  const group = (x, label, members, background) => {
    figure.add(
      panel(x, 16, 136, 124, background),
      text(x + 68, 42, label, centered),
      text(x + 38, 98, String(members.length), { ...centered, size: 42, cls: 'ok' }),
      tick(x + 30, 119),
      text(x + 46, 125, 'Complete', { size: 14 }),
    );
    for (const member of members) {
      const index = all.indexOf(member);
      const cx = x + 77 + (index % 3) * 17;
      const cy = 66 + Math.floor(index / 3) * 16;
      figure.add(`<circle cx="${cx}" cy="${cy}" r="5.5" class="ok"/>\n`);
    }
  };
  group(16, 'Public functions', all, 'plain');
  group(184, 'Called by tests', called, 'plain');
  group(352, 'No direct call', remaining, 'green');
  figure.add(
    text(168, 90, '−', { ...centered, size: 26 }),
    text(336, 90, '=', { ...centered, size: 26 }),
    text(252, 172, remaining.map(name => `${name}()`).join('   '), { ...centered, cls: 'mono ok' }),
  );
  figure.write('set-algebra.svg', {
    height: 192,
    title: 'Which public functions have no direct calls from tests?',
    description: 'Of nine public functions, tests call six directly. The three remaining functions are cancel, refund and reprice. Each set is complete.',
  });
}

function exactVersusGuess() {
  const figure = new Figure();
  figure.add(
    text(24, 34, 'Source', { size: 16, weight: 600 }),
    text(306, 34, 'Text match', centered),
    text(430, 34, 'Getter use', centered),
    note(12, 119, 480, 36, 'green'),
  );
  // `struck` is the width of the line through a source line that the search matched and the getter does not use.
  const rows = [
    ['java', 'order.getTotal()', { found: 'Yes', use: 'Yes' }],
    ['java', 'o.getTotal()', { found: 'Yes', use: 'Yes' }],
    ['kotlin', 'order.total', { found: 'Missed', use: 'Yes' }],
    ['java', '// getTotal is cached', { found: 'Yes', use: 'Comment', struck: 194 }],
    ['kotlin', '"getTotal"', { found: 'Yes', use: 'String', struck: 94 }],
    ['java', 'invoice.getTotal()', { found: 'Yes', use: 'Other getter', struck: 167 }],
  ];
  rows.forEach(([language, source, { found, use, struck }], index) => {
    const y = 66 + index * 38;
    const missed = found === 'Missed';
    figure.add(
      figure.code(24, y, language, source),
      struck ? strike(21, y - 4, struck) : '',
      missed ? cross(270, y - 5) : '',
      text(missed ? 312 : 306, y, found, { ...centered, cls: missed ? 'no' : 'mut' }),
      struck ? cross(374, y - 5) : tick(402, y - 5),
      text(struck ? 388 : 416, y, use, { size: 15, weight: 600, cls: struck ? 'no' : 'ok' }),
    );
  });
  figure.write('exact-vs-guess.svg', {
    height: 278,
    title: 'Searching for getTotal versus finding uses of Order.getTotal',
    description: 'Text search misses the Kotlin property and includes a comment, a string and a different method. The compiler resolves three uses of the getter.',
  });
}

function threeAnswers() {
  const figure = new Figure();
  figure.add(
    panel(16, 16, 144, 80, 'green'),
    panel(180, 16, 144, 80, 'green'),
    panel(344, 16, 144, 80, 'yellow', { dashed: true }),
    text(252, 67, '∅', { ...centered, size: 32, cls: 'ok' }),
    tick(42, 116), text(56, 121, 'Complete', { size: 15, weight: 600 }),
    tick(206, 116), text(220, 121, 'Complete', { size: 15, weight: 600 }),
    question(365, 116), text(379, 121, 'Incomplete', { size: 15, weight: 600 }),
    text(88, 145, 'Exactly these', { ...lettering, anchor: 'middle', cls: 'pen ok' }),
    text(252, 145, 'None in scope', { ...lettering, anchor: 'middle', cls: 'pen ok' }),
    text(416, 145, 'At least these', { ...lettering, anchor: 'middle' }),
  );
  for (const x of [68, 96, 372, 400]) {
    figure.add(`<circle cx="${x}" cy="43" r="7" class="ok"/><circle cx="${x + 12}" cy="69" r="7" class="ok"/>\n`);
  }
  figure.add(text(452, 67, '?', { ...lettering, size: 30, anchor: 'middle' }));
  figure.write('three-answers.svg', {
    height: 164,
    title: 'Check completeness before claiming absence',
    description: 'A complete answer lists every result in scope, even when the set is empty. An incomplete answer leaves room for more results.',
  });
}

function diffReview() {
  const figure = new Figure();
  figure.add(
    text(24, 34, 'Payments.kt', { cls: 'mono', size: 16, weight: 600 }),
    text(480, 34, 'Inside the diff', { cls: 'mut', size: 15, anchor: 'end' }),
    note(14, 48, 476, 34, 'red'),
    text(25, 71, '−', { cls: 'no', size: 18 }),
    figure.code(50, 70, 'kotlin', 'fun transfer(from: Account, to: Account)'),
    note(14, 86, 476, 34, 'green'),
    text(25, 109, '+', { cls: 'ok', size: 18 }),
    figure.code(50, 108, 'kotlin', 'fun transfer(to: Account, from: Account)'),
    text(24, 155, 'kast affected --base main', { cls: 'mono', size: 16, weight: 600 }),
    text(480, 155, 'Outside the diff', { cls: 'mut', size: 15, anchor: 'end' }),
    note(14, 168, 476, 70, 'yellow'),
    ring(16, 172, 190, 30),
    text(32, 192, 'Settlement.kt:118', { cls: 'mono', size: 15, weight: 600 }),
    text(476, 192, 'Production', { cls: 'mut', anchor: 'end', size: 15 }),
    text(32, 224, 'Check the argument order.', lettering),
    text(476, 224, 'Both arguments still compile.', { size: 15, anchor: 'end' }),
    text(32, 265, 'TransferTest.kt:40', { cls: 'mono', size: 15, weight: 600 }),
    text(476, 265, 'Test', { cls: 'mut', anchor: 'end', size: 15 }),
  );
  figure.write('diff-review.svg', {
    height: 290,
    title: 'Review uses outside the diff',
    description: 'The two Account parameters of transfer change places. Check the unchanged uses in Settlement.kt and TransferTest.kt for the old argument order.',
  });
}

function lambdaCallers() {
  const figure = new Figure();
  figure.add(
    text(24, 34, 'Registration', { size: 16, weight: 600 }),
    panel(16, 48, 472, 42),
    figure.code(32, 75, 'kotlin', 'steps.step { target() }'),
    text(472, 75, 'in register()', { anchor: 'end', size: 15 }),
    down(48, 94),
    text(68, 108, 'Steps.step stores the lambda', { cls: 'mut', size: 15 }),
    text(24, 146, 'Invocation', { size: 16, weight: 600 }),
    panel(16, 160, 472, 42, 'green'),
    figure.code(32, 187, 'kotlin', 'for (block in blocks) block()'),
    text(472, 187, 'in Steps.run()', { cls: 'ok', anchor: 'end', weight: 600, size: 15 }),
    down(48, 206),
    text(68, 220, 'The stored lambda calls target()', { cls: 'mut', size: 15 }),
    text(24, 260, 'Caller with the checked rule', { size: 16, weight: 600 }),
    tick(366, 255),
    text(472, 260, 'Steps.run', { cls: 'mono ok', size: 16, weight: 600, anchor: 'end' }),
  );
  figure.write('lambda-callers.svg', {
    height: 282,
    title: 'Who calls target inside the stored lambda?',
    description: 'register passes the lambda to Steps.step. Steps.run invokes the stored block later. A checked declared effect lets Kast name Steps.run as the caller.',
  });
}

function valueFlow() {
  const figure = new Figure();
  const steps = [
    ['loadCustomer()', 'Produces a customer', 'green'],
    ['val customer', 'Stores the return value', 'plain'],
    ['render(customer)', 'Passes an argument', 'plain'],
    ['customer.email', 'Reads a property', 'plain'],
    ['Transport.send(to)', 'Passes the email address', 'yellow'],
  ];
  for (const y of [52, 104, 156, 208]) figure.add(down(50, y));
  steps.forEach(([label, explanation, background], index) => {
    const y = 16 + index * 52;
    figure.add(
      panel(16, y, 222, 36, background),
      figure.code(32, y + 23, 'kotlin', label),
      text(258, y + 23, explanation, { size: 16 }),
    );
  });
  figure.add(
    question(28, 289), text(44, 294, 'Stop', lettering),
    text(98, 294, 'UNRESOLVED_FLOW:EXTERNAL_CALL', { cls: 'mono', size: 15 }),
  );
  figure.write('value-flow.svg', {
    height: 314,
    title: 'Follow one value through the code',
    description: 'The customer returned by loadCustomer goes to render. Its email address goes to Transport.send. The compiler cannot follow this external call.',
  });
}

// The small drawings beside the questions on the overview. Each one shows the shape of the answer.
const QUESTION_STYLE = `<style>
  .node { fill: #FFFFFF; stroke: #14161A; stroke-width: 4; }
  .quiet { fill: #E9EBEF; stroke: #14161A; stroke-width: 4; }
  .answer { fill: #52F56C; stroke: #14161A; stroke-width: 4; }
  .open { fill: #FFE03D; stroke: #14161A; stroke-width: 4; }
  .edge, .found, .pen { fill: none; stroke: #14161A; stroke-width: 5; stroke-linecap: round; stroke-linejoin: round; }
  .found { stroke: #0B7A34; }
  .pen { stroke: #D0142C; }
  @media (prefers-color-scheme: dark) {
    .node { fill: #1B1E24; stroke: #F1F3F5; }
    .quiet { fill: #3A3F49; stroke: #F1F3F5; }
    .answer, .open { stroke: #F1F3F5; }
    .edge { stroke: #F1F3F5; }
    .found { stroke: #52F56C; }
    .pen { stroke: #FF6B78; }
  }
</style>`;

const node = (x, y, cls = 'node', r = 17) => `<circle cx="${x}" cy="${y}" r="${r}" class="${cls}"/>\n`;
const box = (x, y, width, height, cls = 'node', extra = '') =>
  `<path d="${penOutline(x, y, width, height)}" class="${cls}"${extra}/>\n`;

// A bent pen line from one point to another, with an open arrowhead at the second.
function arrow(x1, y1, x2, y2, cls = 'edge') {
  const angle = Math.atan2(y2 - y1, x2 - x1);
  const barb = (turn) => [x2 - 18 * Math.cos(angle + turn), y2 - 18 * Math.sin(angle + turn)]
    .map((value) => value.toFixed(1)).join(' ');
  const bend = `${((x1 + x2) / 2 + (y2 - y1) * 0.06).toFixed(1)} ${((y1 + y2) / 2 - (x2 - x1) * 0.04).toFixed(1)}`;
  return `<path d="M${x1} ${y1}Q${bend} ${x2} ${y2}M${barb(0.55)}L${x2} ${y2}L${barb(-0.55)}" class="${cls}"/>\n`;
}

function picture(file, title, ...parts) {
  writeFileSync(OUTPUT + file,
    '<svg xmlns="http://www.w3.org/2000/svg" width="480" height="128" viewBox="0 0 480 128" role="img" aria-labelledby="t">\n'
    + `<title id="t">${escape(title)}</title>\n${QUESTION_STYLE}\n${parts.join('')}</svg>\n`);
}

function pictures() {
  picture('question-module.svg', 'Two uses go from app to legacy.',
    box(4, 8, 150, 112), box(326, 8, 150, 112, 'quiet'), node(110, 38), node(110, 90), node(372, 64),
    arrow(132, 40, 346, 54, 'found'), arrow(132, 90, 346, 76, 'found'));
  picture('question-walk.svg', 'Three functions in a row lead to the one you ask about.',
    node(40, 64), arrow(62, 64, 150, 64), node(174, 64), arrow(196, 64, 284, 64), node(308, 64),
    arrow(330, 64, 410, 64), node(440, 64, 'answer', 24));
  picture('question-both.svg', 'Two sets overlap. The answer is the overlap.',
    node(200, 64, 'node', 58), node(280, 64, 'node', 58),
    '<path d="M240 22A58 58 0 0 1 240 106A58 58 0 0 1 240 22Z" class="answer"/>\n');
  picture('question-dispatch.svg', 'One call goes through an interface to three implementations.',
    node(50, 64, 'answer', 22), arrow(78, 64, 178, 64), box(188, 38, 96, 52, 'node', ' stroke-dasharray="10 7"'),
    arrow(290, 54, 400, 24), arrow(290, 64, 400, 64), arrow(290, 74, 400, 104), node(424, 20), node(424, 64), node(424, 108));
  picture('question-diff.svg', 'One change has three uses. One of them still needs a look.',
    box(60, 38, 96, 52, 'quiet'), '<path d="M78 66c18 -4 40 1 60 -3" class="pen"/>\n',
    arrow(164, 54, 300, 24), arrow(164, 64, 300, 64), arrow(164, 74, 292, 102), node(326, 20, 'quiet', 14),
    node(326, 64, 'quiet', 14), node(326, 104, 'open', 14),
    '<path d="M334 82C308 80 290 92 291 105C292 118 312 125 330 124C350 123 363 114 362 102C361 90 342 81 318 84" class="pen"/>\n');
  picture('question-value.svg', 'A value moves through three places to a fourth.',
    node(50, 34), arrow(70, 42, 134, 62), node(158, 70), arrow(180, 70, 256, 70), node(280, 70),
    arrow(300, 62, 376, 34), node(400, 26, 'answer'));
}

setAlgebra();
pictures();
exactVersusGuess();
threeAnswers();
diffReview();
lambdaCallers();
valueFlow();
highlighter.dispose();
