// Freeze gate for the broad evaluation. It owns the fairness rules a case catalog must meet
// before any participant session runs, and rejects the catalog with typed findings when one
// fails. Pure checks over explicit inputs; the CLI at the bottom only reads files.
//
// Catalog contract (`broad-cases.json`, schema 2). Every case has `id`, `frame` (D, C, N or E),
// `repository`, `revision`, `prompt`, `scope` and `expected`. Frame-specific fields:
//   D: `declaration` {kind, name, file, first, last, module, owner?}, `template`, `draw`
//      {seed, inventoryIndex, replacementOf?, replacementReason?}, `evidence` (path).
//   C: `upstreamCommit`, `withheldTests` (paths), `receipt` (path).
//   N, E: no extra fields; `expected` is the fixed answer.
// D evidence (`evidence.json`): `compileBreak` {status, sites}, `bytecode` {status, sites,
// blindSpot?}, `explained` {site: category}, `adjudication`? (text), `admitted` (boolean).
// C receipt (`receipt.json`): `testsFailWithoutChange`, `testsPassWithChange`,
// `behaviorCheck` {path, sha256}, `modulesCompile` (booleans except behaviorCheck).
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { admitParticipantSurface } from './participant-surface.mjs';

export const catalogSchema = 2;
export const frames = Object.freeze(['D', 'C', 'N', 'E']);
export const perRepository = Object.freeze({ D: 15, C: 5, N: 5 });
export const declarationKinds = Object.freeze([
  'class', 'interface', 'object', 'function', 'property', 'constructor', 'override-member',
]);
export const templates = Object.freeze(['callers', 'uses', 'hierarchy', 'unused', 'rename']);
// Bytecode cannot see these uses; a compile-break site missing from bytecode must be one of them.
export const blindSpots = Object.freeze([
  'inline-function', 'const-val', 'backing-field-access', 'type-reference', 'annotation',
  'bodiless-member', 'no-jvm-method',
]);
// A text hit for the name that is not a use of the declaration.
export const nonUses = Object.freeze(['comment', 'string', 'import', 'other-declaration', 'declaration']);
// Most production declarations are used. A repository whose D answers are mostly empty signals a
// broken oracle, not a population fact; the bound is fixed before any draw.
export const maxEmptyShare = 1 / 3;
const siteTemplates = new Set(['callers', 'uses']);
// Product names that are not also API vocabulary. "Spring", "Ktor" and "coroutines" stay
// allowed: a user in those codebases names their APIs.
const repositoryNames = /\b(ktfmt|komga|facebook|gotson)\b/i;
const commitId = /\b(?=[0-9a-f]*\d)[0-9a-f]{7,40}\b/;
const normalizedSite = /^(?!\/)(?!.*(?:private\/var|\/tmp\/|\.\.\/))[^:\s]+:\d+$/;

const finding = (id, code, detail) => Object.freeze({ id, code, detail });

// Templates that fit each kind. An override member is asked about its hierarchy, never its
// callers: calls reach it through the base declaration, not by static resolution.
export function templateFits(kind, template) {
  if (kind === 'override-member') return template === 'hierarchy';
  if (kind === 'class' || kind === 'interface') return template !== 'callers';
  return template !== 'hierarchy';
}

// Fairness rules for one D case and its evidence. Returns findings; empty means admitted.
export function checkDeclarationCase(entry, evidence, { inventory, curated }) {
  const out = [];
  const { declaration: decl, draw } = entry;
  if (!decl || !declarationKinds.includes(decl.kind)) out.push(finding(entry.id, 'D_KIND', decl?.kind));
  else if (!templates.includes(entry.template) || !templateFits(decl.kind, entry.template)) {
    out.push(finding(entry.id, 'D_TEMPLATE', `${decl.kind}/${entry.template}`));
  }
  const drawn = Number.isInteger(draw?.inventoryIndex) ? inventory[draw.inventoryIndex] : undefined;
  if (!Number.isInteger(draw?.seed) || !drawn ||
      drawn.file !== decl?.file || drawn.name !== decl?.name || drawn.first !== decl?.first) {
    out.push(finding(entry.id, 'D_NOT_FROM_INVENTORY', draw?.inventoryIndex));
  }
  if (decl?.file && !entry.prompt?.includes(decl.file)) {
    out.push(finding(entry.id, 'D_PROMPT_FILE_MISMATCH', decl.file));
  }
  if (draw?.replacementOf !== undefined && !draw.replacementReason) {
    out.push(finding(entry.id, 'D_REPLACEMENT_UNEXPLAINED', draw.replacementOf));
  }
  const expected = JSON.stringify([...(entry.expected ?? [])].sort());
  for (const prior of curated) {
    const sameAnswer = entry.expected?.length > 0 && JSON.stringify([...prior.expected].sort()) === expected;
    const sameDeclaration = decl && prior.task.includes(decl.file) && prior.task.includes(decl.name);
    if (sameAnswer || sameDeclaration) out.push(finding(entry.id, 'D_CURATED_OVERLAP', prior.id));
  }
  if (!evidence) return [...out, finding(entry.id, 'D_EVIDENCE_MISSING', entry.evidence)];
  const compile = evidence.compileBreak;
  if (compile?.status !== 'PASS' || !Array.isArray(compile.sites)) {
    out.push(finding(entry.id, 'D_COMPILE_BREAK_FAILED', compile?.status));
    return out;
  }
  const bad = compile.sites.filter(site => !normalizedSite.test(site));
  if (bad.length) out.push(finding(entry.id, 'D_SITE_NOT_NORMALIZED', bad[0]));
  const bytecode = evidence.bytecode ?? {};
  const explained = evidence.explained ?? {};
  // A written adjudication counts only for the sites it names: a generic paragraph that names
  // no line settles nothing.
  const adjudication = typeof evidence.adjudication === 'string' ? evidence.adjudication : '';
  const adjudicates = site => adjudication.includes(site);
  if (bytecode.status === 'LOCATED') {
    if (!Array.isArray(bytecode.sites)) out.push(finding(entry.id, 'D_BYTECODE_MALFORMED', null));
    const compiled = new Set(compile.sites);
    const extra = (bytecode.sites ?? []).filter(site => !compiled.has(site) && !adjudicates(site));
    if (extra.length) out.push(finding(entry.id, 'D_BYTECODE_SITE_UNMATCHED', extra[0]));
    const seen = new Set(bytecode.sites ?? []);
    for (const site of compile.sites.filter(site => !seen.has(site))) {
      if (!blindSpots.includes(explained[site]) && !adjudicates(site)) {
        out.push(finding(entry.id, 'D_COMPILE_SITE_UNEXPLAINED', site));
      }
    }
  } else if (!blindSpots.includes(bytecode.blindSpot)) {
    // NOT_LOCATED or AMBIGUOUS has no answer; it may stand only for a named blind spot.
    out.push(finding(entry.id, 'D_BYTECODE_NOT_LOCATED', bytecode.status));
  }
  // An empty answer is the claim most easily produced by a broken oracle: a rename that never
  // applied, a module that never compiled. It must be corroborated by a word search for the name
  // in scope, and every hit other than the declaration itself explained as a non-use.
  if (compile.sites.length === 0) {
    const hits = evidence.textCheck?.hits;
    if (!Array.isArray(hits)) out.push(finding(entry.id, 'D_EMPTY_UNCORROBORATED', null));
    else {
      for (const hit of hits) {
        if (!nonUses.includes(explained[hit])) out.push(finding(entry.id, 'D_TEXT_HIT_UNEXPLAINED', hit));
      }
    }
  }
  if (evidence.admitted !== true) out.push(finding(entry.id, 'D_NOT_ADMITTED', null));
  if (siteTemplates.has(entry.template)) {
    const admitted = JSON.stringify([...new Set(compile.sites)].sort());
    if (admitted !== expected) out.push(finding(entry.id, 'D_EXPECTED_NOT_EVIDENCE', null));
  }
  return out;
}

export function checkCommitCase(entry, receipt) {
  const out = [];
  if (!receipt) return [finding(entry.id, 'C_RECEIPT_MISSING', entry.receipt)];
  if (receipt.testsFailWithoutChange !== true) out.push(finding(entry.id, 'C_TESTS_DO_NOT_DISCRIMINATE', 'pass before'));
  if (receipt.testsPassWithChange !== true) out.push(finding(entry.id, 'C_TESTS_DO_NOT_DISCRIMINATE', 'fail after'));
  if (receipt.modulesCompile !== true) out.push(finding(entry.id, 'C_MODULES_DO_NOT_COMPILE', null));
  if (!receipt.behaviorCheck?.path || !/^[0-9a-f]{64}$/.test(receipt.behaviorCheck?.sha256 ?? '')) {
    out.push(finding(entry.id, 'C_BEHAVIOR_CHECK_MISSING', null));
  }
  for (const test of entry.withheldTests ?? []) {
    const stem = test.split('/').pop().replace(/\.(kt|java)$/, '');
    if (stem && entry.prompt.includes(stem)) out.push(finding(entry.id, 'C_PROMPT_NAMES_TEST', stem));
  }
  if (!entry.withheldTests?.length) out.push(finding(entry.id, 'C_NO_WITHHELD_TESTS', null));
  return out;
}

// Checks every case can fail regardless of frame: prompt blinding, stated scope, answer shape.
export function checkCommon(entry) {
  const out = [];
  if (!frames.includes(entry.frame)) return [finding(entry.id, 'FRAME_UNKNOWN', entry.frame)];
  const surface = admitParticipantSurface({ prompt: entry.prompt ?? '', directory: '/tmp/project-abcdef' });
  if (surface.state !== 'ADMITTED') out.push(finding(entry.id, 'PROMPT_NOT_BLINDED', surface.findings?.[0]?.code));
  // A file path names the product in its packages; the agent sees those paths anyway, and a prompt
  // must name the real file. Only prose outside paths may not name the product.
  const prose = (entry.prompt ?? '').split(/\s+/).filter(token => !token.includes('/')).join(' ');
  if (repositoryNames.test(prose)) out.push(finding(entry.id, 'PROMPT_NAMES_REPOSITORY', prose.match(repositoryNames)[0]));
  if (commitId.test(entry.prompt ?? '')) out.push(finding(entry.id, 'PROMPT_NAMES_COMMIT', entry.prompt.match(commitId)[0]));
  // Only a declaration question has a search scope; build-file and doc questions do not.
  if (entry.frame === 'D' && (typeof entry.scope !== 'string' || !entry.prompt?.includes(entry.scope))) {
    out.push(finding(entry.id, 'SCOPE_NOT_STATED', entry.scope));
  }
  if (entry.frame !== 'C' && entry.expected === undefined) out.push(finding(entry.id, 'EXPECTED_MISSING', null));
  return out;
}

export function checkCounts(cases) {
  const out = [];
  const repositories = [...new Set(cases.filter(entry => entry.frame !== 'E').map(entry => entry.repository))];
  for (const repository of repositories) {
    for (const [frame, wanted] of Object.entries(perRepository)) {
      const found = cases.filter(entry => entry.repository === repository && entry.frame === frame).length;
      if (found !== wanted) out.push(finding(repository, 'COUNT', `${frame} ${found}/${wanted}`));
    }
  }
  const ids = cases.map(entry => entry.id);
  if (new Set(ids).size !== ids.length) out.push(finding('catalog', 'DUPLICATE_ID', null));
  return out;
}

// The whole gate over loaded inputs. `load(path)` returns parsed JSON or undefined. A slice
// (an early subset run before the full catalog freezes) skips only the count rule; every case in
// it meets every other rule, and its results are reported as a slice, never as the pilot.
export function runGate({ catalog, inventory, curated, load, slice = false }) {
  if (catalog?.schema !== catalogSchema || !Array.isArray(catalog.cases)) {
    return { pass: false, slice, findings: [finding('catalog', 'SCHEMA', catalog?.schema)] };
  }
  const findings = slice ? [] : [...checkCounts(catalog.cases)];
  const evidenceById = new Map();
  for (const entry of catalog.cases) {
    findings.push(...checkCommon(entry));
    if (entry.frame === 'D') {
      const evidence = load(entry.evidence);
      evidenceById.set(entry.id, evidence);
      findings.push(...checkDeclarationCase(entry, evidence, { inventory, curated }));
    }
    if (entry.frame === 'C') findings.push(...checkCommitCase(entry, load(entry.receipt)));
  }
  findings.push(...checkDeclarationSet(catalog.cases.filter(entry => entry.frame === 'D'), evidenceById));
  return { pass: findings.length === 0, slice, findings };
}

// Rules over a repository's D cases together: implausibly many empty answers, and one
// adjudication paragraph pasted into several cases.
export function checkDeclarationSet(cases, evidenceById) {
  const out = [];
  for (const repository of new Set(cases.map(entry => entry.repository))) {
    const own = cases.filter(entry => entry.repository === repository);
    const empty = own.filter(entry => evidenceById.get(entry.id)?.compileBreak?.sites?.length === 0).length;
    if (own.length > 0 && empty / own.length > maxEmptyShare) {
      out.push(finding(repository, 'D_EMPTY_SHARE_IMPLAUSIBLE', `${empty}/${own.length}`));
    }
  }
  const seen = new Map();
  for (const entry of cases) {
    const text = evidenceById.get(entry.id)?.adjudication?.trim();
    if (!text) continue;
    if (seen.has(text)) out.push(finding(entry.id, 'D_ADJUDICATION_BOILERPLATE', seen.get(text)));
    else seen.set(text, entry.id);
  }
  return out;
}

const sha256 = text => createHash('sha256').update(text).digest('hex');

function readJson(path) {
  try { return JSON.parse(readFileSync(path, 'utf8')); } catch { return undefined; }
}

// usage: node broad-freeze-gate.mjs [--slice] CATALOG INVENTORY CURATED_DIR
if (import.meta.url === `file://${process.argv[1]}`) {
  const slice = process.argv.includes('--slice');
  const [catalogPath, inventoryPath, curatedDir] = process.argv.slice(2).filter(arg => arg !== '--slice');
  if (!catalogPath || !inventoryPath || !curatedDir) {
    console.error('usage: node broad-freeze-gate.mjs [--slice] CATALOG INVENTORY CURATED_DIR');
    process.exit(64);
  }
  const { readdirSync } = await import('node:fs');
  const curated = readdirSync(curatedDir)
    .filter(name => /^(ktfmt|spring|coroutines)-.*\.json$/.test(name) || /\.cases\.json$/.test(name))
    .flatMap(name => readJson(join(curatedDir, name))?.cases ?? [])
    .filter(entry => typeof entry?.task === 'string' && Array.isArray(entry?.expected));
  const catalogText = readFileSync(catalogPath, 'utf8');
  const base = dirname(resolve(catalogPath));
  const inventoryJson = readJson(inventoryPath);
  const result = runGate({
    catalog: JSON.parse(catalogText),
    inventory: inventoryJson?.declarations ?? inventoryJson ?? [],
    curated,
    load: path => (typeof path === 'string' ? readJson(resolve(base, path)) : undefined),
    slice,
  });
  console.log(JSON.stringify({ ...result, catalogSha256: sha256(catalogText) }, null, 2));
  process.exit(result.pass ? 0 : 1);
}
