// Renders the figures of the public documentation into docs/public/images/value.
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
  .mut { fill: #575D68; }
  .acc { fill: #3154C7; }
  .acc-s { stroke: #3154C7; }
  .acc-soft { fill: #EEF2FF; }
  .warn { fill: #B45309; }
  .warn-s { stroke: #B45309; }
  .warn-soft { fill: #FDF3E7; }
  .bad { fill: #B91C1C; }
  .bad-soft { fill: #FDECEC; }
  .tick { stroke: #FFFFFF; }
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
    .bad-soft { fill: #3D1F1F; }
    .tick { stroke: #171816; }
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
    + `<path d="M${x - 4} ${y} l3 3 l5 -6" fill="none" class="tick" stroke-width="2" `
    + 'stroke-linecap="round" stroke-linejoin="round"/>\n';
}

const centered = { anchor: 'middle', size: 15, weight: 600 };
const panel = (x, y, width, height, cls = 'panel') =>
  `<rect x="${x}" y="${y}" width="${width}" height="${height}" rx="9" class="${cls}"/>\n`;
const down = (x, y) =>
  `<path d="M${x} ${y} v16 m-5 -5 l5 5 5 -5" fill="none" class="line-s" stroke-width="2"/>\n`;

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
      + `<rect class="card" x="0.5" y="0.5" width="${width - 1}" height="${height - 1}" rx="14"/>\n`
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
      text(x + 38, 98, String(members.length), { ...centered, size: 42, cls: 'acc' }),
      check(x + 31, 120),
      text(x + 46, 125, 'Complete', { size: 14 }),
    );
    for (const member of members) {
      const index = all.indexOf(member);
      const cx = x + 77 + (index % 3) * 17;
      const cy = 66 + Math.floor(index / 3) * 16;
      figure.add(`<circle cx="${cx}" cy="${cy}" r="5.5" class="acc"/>\n`);
    }
  };
  group(16, 'Public functions', all, 'panel');
  group(184, 'Called by tests', called, 'panel');
  group(352, 'No direct call', remaining, 'acc-soft');
  figure.add(
    text(168, 90, '−', { ...centered, size: 26 }),
    text(336, 90, '=', { ...centered, size: 26 }),
    text(252, 172, remaining.map(name => `${name}()`).join('   '), { ...centered, cls: 'mono acc' }),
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
    panel(12, 119, 480, 36, 'acc-soft'),
  );
  const rows = [
    ['java', 'order.getTotal()', 'Yes', 'Yes'],
    ['java', 'o.getTotal()', 'Yes', 'Yes'],
    ['kotlin', 'order.total', 'Missed', 'Yes'],
    ['java', '// getTotal is cached', 'Yes', 'Comment'],
    ['kotlin', '"getTotal"', 'Yes', 'String'],
    ['java', 'invoice.getTotal()', 'Yes', 'Other getter'],
  ];
  rows.forEach(([language, source, match, use], index) => {
    const y = 66 + index * 38;
    figure.add(
      figure.code(24, y, language, source),
      text(306, y, match, { ...centered, cls: 'mut' }),
      text(430, y, use, { ...centered, cls: 'acc' }),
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
    panel(16, 16, 144, 80, 'acc-soft'),
    panel(180, 16, 144, 80, 'acc-soft'),
    panel(344, 16, 144, 80, 'warn-soft'),
    '<rect x="344" y="16" width="144" height="80" rx="9" class="warn-s" stroke-dasharray="5 5" fill="none"/>',
    check(139, 36), check(303, 36),
    text(252, 67, '∅', { ...centered, size: 32, cls: 'acc' }),
    text(453, 66, '?', { ...centered, size: 28, cls: 'warn' }),
    text(88, 121, 'Complete', centered),
    text(252, 121, 'Complete', centered),
    text(416, 121, 'Incomplete', centered),
    text(88, 144, 'Exactly these', { ...centered, cls: 'acc' }),
    text(252, 144, 'None in scope', { ...centered, cls: 'acc' }),
    text(416, 144, 'At least these', { ...centered, cls: 'warn' }),
  );
  for (const x of [58, 86, 366, 394]) {
    figure.add(`<circle cx="${x}" cy="43" r="7" class="acc"/><circle cx="${x + 12}" cy="69" r="7" class="acc"/>\n`);
  }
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
    panel(14, 48, 476, 34, 'bad-soft'),
    text(25, 71, '−', { cls: 'bad', size: 18 }),
    figure.code(50, 70, 'kotlin', 'fun transfer(from: Account, to: Account)'),
    panel(14, 86, 476, 34, 'acc-soft'),
    text(25, 109, '+', { cls: 'acc', size: 18 }),
    figure.code(50, 108, 'kotlin', 'fun transfer(to: Account, from: Account)'),
    text(24, 155, 'kast affected --base main', { cls: 'mono', size: 16, weight: 600 }),
    text(480, 155, 'Outside the diff', { cls: 'mut', size: 15, anchor: 'end' }),
    panel(14, 168, 476, 70, 'warn-soft'),
    text(26, 192, 'Settlement.kt:118', { cls: 'mono', size: 15, weight: 600 }),
    text(476, 192, 'Production', { cls: 'mut', anchor: 'end', size: 15 }),
    text(26, 221, 'Check the argument order. Both arguments still compile.', { cls: 'warn', size: 15 }),
    text(26, 265, 'TransferTest.kt:40', { cls: 'mono', size: 15, weight: 600 }),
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
    panel(16, 160, 472, 42, 'acc-soft'),
    figure.code(32, 187, 'kotlin', 'for (block in blocks) block()'),
    text(472, 187, 'in Steps.run()', { cls: 'acc', anchor: 'end', weight: 600, size: 15 }),
    down(48, 206),
    text(68, 220, 'The stored lambda calls target()', { cls: 'mut', size: 15 }),
    text(24, 260, 'Caller with the checked rule', { size: 16, weight: 600 }),
    text(472, 260, 'Steps.run', { cls: 'mono acc', size: 16, weight: 600, anchor: 'end' }),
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
    ['loadCustomer()', 'Produces a customer', 'acc-soft'],
    ['val customer', 'Stores the return value', 'panel'],
    ['render(customer)', 'Passes an argument', 'panel'],
    ['customer.email', 'Reads a property', 'panel'],
    ['Transport.send(to)', 'Passes the email address', 'warn-soft'],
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
    text(20, 294, 'Stop', { cls: 'warn', size: 16, weight: 600 }),
    text(80, 294, 'UNRESOLVED_FLOW:EXTERNAL_CALL', { cls: 'mono warn', size: 15 }),
  );
  figure.write('value-flow.svg', {
    height: 314,
    title: 'Follow one value through the code',
    description: 'The customer returned by loadCustomer goes to render. Its email address goes to Transport.send. The compiler cannot follow this external call.',
  });
}

// The small drawings beside the questions on the overview. Each one shows the shape of the answer.
const QUESTION_STYLE = `<style>
  .node { fill: #FFFFFF; stroke: #1B1C1A; stroke-width: 4; }
  .quiet { fill: #E4E4DF; stroke: #1B1C1A; stroke-width: 4; }
  .answer { fill: #8FA7FF; stroke: #1B1C1A; stroke-width: 4; }
  .edge { fill: none; stroke: #1B1C1A; stroke-width: 5; stroke-linecap: round; stroke-linejoin: round; }
  .mark { fill: none; stroke: #3154C7; stroke-width: 5; stroke-linecap: round; stroke-linejoin: round; }
  @media (prefers-color-scheme: dark) {
    .node { fill: #1F201E; stroke: #ECECE8; }
    .quiet { fill: #43453E; stroke: #ECECE8; }
    .answer { fill: #3154C7; stroke: #ECECE8; }
    .edge { stroke: #ECECE8; }
    .mark { stroke: #8FA7FF; }
  }
</style>`;

const node = (x, y, cls = 'node', r = 17) => `<circle cx="${x}" cy="${y}" r="${r}" class="${cls}"/>\n`;
const box = (x, y, width, height, cls = 'node', extra = '') =>
  `<rect x="${x}" y="${y}" width="${width}" height="${height}" rx="9" class="${cls}"${extra}/>\n`;

// A line from one point to another, with an arrowhead at the second.
function arrow(x1, y1, x2, y2, cls = 'edge') {
  const angle = Math.atan2(y2 - y1, x2 - x1);
  const barb = (turn) => [x2 - 18 * Math.cos(angle + turn), y2 - 18 * Math.sin(angle + turn)]
    .map((value) => value.toFixed(1)).join(' ');
  return `<path d="M${x1} ${y1}L${x2} ${y2}M${barb(0.55)}L${x2} ${y2}L${barb(-0.55)}" class="${cls}"/>\n`;
}

function question(file, title, ...parts) {
  writeFileSync(OUTPUT + file,
    '<svg xmlns="http://www.w3.org/2000/svg" width="480" height="128" viewBox="0 0 480 128" role="img" aria-labelledby="t">\n'
    + `<title id="t">${escape(title)}</title>\n${QUESTION_STYLE}\n${parts.join('')}</svg>\n`);
}

function questions() {
  question('question-module.svg', 'Two uses go from app to legacy.',
    box(4, 8, 150, 112), box(326, 8, 150, 112, 'quiet'), node(110, 38), node(110, 90), node(372, 64),
    arrow(132, 40, 348, 58, 'mark'), arrow(132, 90, 348, 72, 'mark'));
  question('question-walk.svg', 'Three functions in a row lead to the one you ask about.',
    node(40, 64), arrow(62, 64, 150, 64), node(174, 64), arrow(196, 64, 284, 64), node(308, 64),
    arrow(330, 64, 410, 64), node(440, 64, 'answer', 24));
  question('question-both.svg', 'Two sets overlap. The answer is the overlap.',
    node(200, 64, 'node', 58), node(280, 64, 'node', 58),
    '<path d="M240 22A58 58 0 0 1 240 106A58 58 0 0 1 240 22Z" class="answer"/>\n');
  question('question-dispatch.svg', 'One call goes through an interface to three implementations.',
    node(50, 64, 'answer', 22), arrow(78, 64, 178, 64), box(188, 38, 96, 52, 'node', ' stroke-dasharray="10 7"'),
    arrow(290, 54, 400, 24), arrow(290, 64, 400, 64), arrow(290, 74, 400, 104), node(424, 20), node(424, 64), node(424, 108));
  question('question-diff.svg', 'One change has three uses. One of them still needs a look.',
    box(60, 38, 96, 52, 'quiet'), '<path d="M78 64h60" class="mark"/>\n',
    arrow(164, 54, 300, 24), arrow(164, 64, 300, 64), arrow(164, 74, 292, 102), node(326, 20, 'quiet', 14),
    node(326, 64, 'quiet', 14), node(326, 106, 'answer', 14), '<ellipse cx="326" cy="106" rx="32" ry="20" class="mark"/>\n');
  question('question-value.svg', 'A value moves through three places to a fourth.',
    node(50, 34), arrow(70, 42, 134, 62), node(158, 70), arrow(180, 70, 256, 70), node(280, 70),
    arrow(300, 62, 376, 34), node(400, 26, 'answer'));
}

setAlgebra();
questions();
exactVersusGuess();
threeAnswers();
diffReview();
lambdaCallers();
valueFlow();
highlighter.dispose();
