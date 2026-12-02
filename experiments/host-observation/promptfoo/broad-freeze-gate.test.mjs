// Right and wrong controls for the broad-evaluation freeze gate. Each wrong case changes one
// fact of an otherwise admitted case and must produce exactly the expected finding code.
import assert from 'node:assert/strict';
import test from 'node:test';
import { checkCommitCase, checkCommon, checkCounts, checkDeclarationCase, checkDeclarationSet, runGate, templateFits } from './broad-freeze-gate.mjs';

const file = 'core/src/main/kotlin/a/Formatter.kt';
const inventory = [
  { name: 'other', file, first: 3 },
  { name: 'format', file, first: 10 },
];
const curated = [{ id: 'prior-1', task: 'Which call sites resolve to Report.render in core/src/main/kotlin/a/Report.kt?', expected: ['core/src/main/kotlin/a/Main.kt:9'] }];
const scope = 'in the production and test code of every module';
const sites = ['core/src/main/kotlin/a/Main.kt:4', 'core/src/test/kotlin/a/FormatterTest.kt:12'];

function declarationCase(overrides = {}) {
  return {
    id: 'd-1', frame: 'D', repository: 'r1', revision: 'abc', scope, template: 'callers',
    prompt: `Which lines call format(String), declared in ${file} at line 10, ${scope}? Return a JSON array of path:line strings.`,
    expected: [...sites],
    declaration: { kind: 'function', name: 'format', file, first: 10, last: 14, module: 'core' },
    draw: { seed: 20261202, inventoryIndex: 1 },
    evidence: 'oracles/d-1/evidence.json',
    ...overrides,
  };
}

function evidence(overrides = {}) {
  return {
    compileBreak: { status: 'PASS', sites: [...sites] },
    bytecode: { status: 'LOCATED', sites: [sites[0]] },
    explained: { [sites[1]]: 'inline-function' },
    admitted: true,
    ...overrides,
  };
}

const codes = findings => findings.map(found => found.code);
const context = { inventory, curated };

test('an admitted declaration case passes', () => {
  assert.deepEqual(checkDeclarationCase(declarationCase(), evidence(), context), []);
  assert.deepEqual(checkCommon(declarationCase()), []);
});

test('each broken fairness rule yields its own finding', () => {
  const cases = [
    [declarationCase({ declaration: { ...declarationCase().declaration, kind: 'local' } }), evidence(), 'D_KIND'],
    [declarationCase({ declaration: { ...declarationCase().declaration, kind: 'override-member' } }), evidence(), 'D_TEMPLATE'],
    [declarationCase({ draw: { seed: 20261202, inventoryIndex: 0 } }), evidence(), 'D_NOT_FROM_INVENTORY'],
    [declarationCase({ draw: { inventoryIndex: 1 } }), evidence(), 'D_NOT_FROM_INVENTORY'],
    [declarationCase({ draw: { seed: 1, inventoryIndex: 1, replacementOf: 7 } }), evidence(), 'D_REPLACEMENT_UNEXPLAINED'],
    [declarationCase({ expected: ['core/src/main/kotlin/a/Main.kt:9'] }), evidence({ compileBreak: { status: 'PASS', sites: ['core/src/main/kotlin/a/Main.kt:9'] }, bytecode: { status: 'LOCATED', sites: ['core/src/main/kotlin/a/Main.kt:9'] }, explained: {} }), 'D_CURATED_OVERLAP'],
    [declarationCase(), undefined, 'D_EVIDENCE_MISSING'],
    [declarationCase(), evidence({ compileBreak: { status: 'FAILED', sites: [] } }), 'D_COMPILE_BREAK_FAILED'],
    [declarationCase({ expected: ['private/var/folders/x/fixture/core/A.kt:3'] }), evidence({ compileBreak: { status: 'PASS', sites: ['private/var/folders/x/fixture/core/A.kt:3'] }, bytecode: { status: 'LOCATED', sites: ['private/var/folders/x/fixture/core/A.kt:3'] }, explained: {} }), 'D_SITE_NOT_NORMALIZED'],
    [declarationCase(), evidence({ bytecode: { status: 'LOCATED', sites: [sites[0], 'core/src/main/kotlin/a/X.kt:1'] } }), 'D_BYTECODE_SITE_UNMATCHED'],
    [declarationCase(), evidence({ explained: {} }), 'D_COMPILE_SITE_UNEXPLAINED'],
    [declarationCase(), evidence({ explained: { [sites[1]]: 'looked fine' } }), 'D_COMPILE_SITE_UNEXPLAINED'],
    [declarationCase(), evidence({ bytecode: { status: 'NOT_LOCATED', sites: null } }), 'D_BYTECODE_NOT_LOCATED'],
    [declarationCase(), evidence({ admitted: false }), 'D_NOT_ADMITTED'],
    [declarationCase({ expected: [sites[0]] }), evidence(), 'D_EXPECTED_NOT_EVIDENCE'],
  ];
  for (const [entry, proof, code] of cases) {
    assert.deepEqual(codes(checkDeclarationCase(entry, proof, context)), [code], code);
  }
});

test('a named blind spot or a written adjudication admits a bytecode gap, nothing else does', () => {
  const notLocated = evidence({ bytecode: { status: 'NOT_LOCATED', sites: null, blindSpot: 'inline-function' }, explained: {} });
  assert.deepEqual(checkDeclarationCase(declarationCase(), notLocated, context), []);
  const adjudicated = evidence({ explained: {}, adjudication: `${sites[1]} calls format through a test helper the bytecode inlines.` });
  assert.deepEqual(checkDeclarationCase(declarationCase(), adjudicated, context), []);
  assert.deepEqual(codes(checkDeclarationCase(declarationCase(), evidence({ explained: {}, adjudication: '  ' }), context)), ['D_COMPILE_SITE_UNEXPLAINED']);
  // A generic paragraph that names no disputed site settles nothing.
  const generic = evidence({ explained: {}, adjudication: 'The bytecode cross-check differs because of accessors, inline or synthetic code.' });
  assert.deepEqual(codes(checkDeclarationCase(declarationCase(), generic, context)), ['D_COMPILE_SITE_UNEXPLAINED']);
});

const emptyEvidence = overrides => evidence({ compileBreak: { status: 'PASS', sites: [] }, bytecode: { status: 'LOCATED', sites: [] }, explained: {}, ...overrides });

test('an empty answer needs a word search whose every hit is explained as a non-use', () => {
  const entry = declarationCase({ template: 'unused', expected: ['unused'] });
  assert.deepEqual(codes(checkDeclarationCase(entry, emptyEvidence(), context)), ['D_EMPTY_UNCORROBORATED']);
  const hit = 'core/src/main/kotlin/a/Main.kt:7';
  assert.deepEqual(codes(checkDeclarationCase(entry, emptyEvidence({ textCheck: { hits: [hit] } }), context)), ['D_TEXT_HIT_UNEXPLAINED']);
  assert.deepEqual(codes(checkDeclarationCase(entry, emptyEvidence({ textCheck: { hits: [hit] }, explained: { [hit]: 'type-reference' } }), context)), ['D_TEXT_HIT_UNEXPLAINED']);
  assert.deepEqual(checkDeclarationCase(entry, emptyEvidence({ textCheck: { hits: [hit] }, explained: { [hit]: 'comment' } }), context), []);
});

test('a prompt must name the declaration file as it is', () => {
  const entry = declarationCase({ prompt: declarationCase().prompt.replace('core/src/main/kotlin/a/', 'core/src/main/kotlin/b/') });
  assert.deepEqual(codes(checkDeclarationCase(entry, evidence(), context)), ['D_PROMPT_FILE_MISMATCH']);
  const product = declarationCase({ prompt: `Which lines call format in core/src/main/kotlin/org/ktfmt/F.kt ${scope}?` });
  assert.deepEqual(checkCommon(product), []);
  assert.deepEqual(codes(checkCommon(declarationCase({ prompt: `Where does ktfmt call format ${scope}?` }))), ['PROMPT_NAMES_REPOSITORY']);
});

test('a repository with mostly empty answers, or pasted adjudications, is rejected', () => {
  const make = index => declarationCase({ id: `d-${index}`, template: 'unused', expected: ['unused'] });
  const cases = [make(1), make(2), make(3)];
  const empty = new Map(cases.map(entry => [entry.id, emptyEvidence({ textCheck: { hits: [] } })]));
  assert.deepEqual(codes(checkDeclarationSet(cases, empty)), ['D_EMPTY_SHARE_IMPLAUSIBLE']);
  const mixed = new Map(cases.map((entry, index) => [entry.id, index === 0 ? emptyEvidence({ textCheck: { hits: [] } }) : evidence()]));
  assert.deepEqual(checkDeclarationSet(cases, mixed), []);
  const pasted = new Map(cases.map(entry => [entry.id, evidence({ adjudication: 'Same reason for every case.' })]));
  assert.deepEqual(codes(checkDeclarationSet(cases, pasted)), ['D_ADJUDICATION_BOILERPLATE', 'D_ADJUDICATION_BOILERPLATE']);
});

test('a hierarchy or unused question is not compared with the use-site set', () => {
  const entry = declarationCase({ template: 'unused', expected: ['used'] });
  assert.deepEqual(checkDeclarationCase(entry, evidence(), context), []);
});

test('override members get only the hierarchy template; classes are never asked for callers', () => {
  assert.equal(templateFits('override-member', 'hierarchy'), true);
  assert.equal(templateFits('override-member', 'callers'), false);
  assert.equal(templateFits('class', 'callers'), false);
  assert.equal(templateFits('function', 'hierarchy'), false);
  assert.equal(templateFits('function', 'rename'), true);
});

const receipt = { testsFailWithoutChange: true, testsPassWithChange: true, modulesCompile: true, behaviorCheck: { path: 'checks/c-1.sh', sha256: 'a'.repeat(64) } };
const commitCase = { id: 'c-1', frame: 'C', repository: 'r1', prompt: 'Make blank lines inside brackets keep their indentation.', withheldTests: ['core/src/test/kotlin/a/BracketTest.kt'], receipt: 'receipts/c-1.json' };

test('a commit case needs tests that fail without the change and pass with it', () => {
  assert.deepEqual(checkCommitCase(commitCase, receipt), []);
  assert.deepEqual(codes(checkCommitCase(commitCase, { ...receipt, testsFailWithoutChange: false })), ['C_TESTS_DO_NOT_DISCRIMINATE']);
  assert.deepEqual(codes(checkCommitCase(commitCase, { ...receipt, modulesCompile: false })), ['C_MODULES_DO_NOT_COMPILE']);
  assert.deepEqual(codes(checkCommitCase(commitCase, { ...receipt, behaviorCheck: { path: 'x' } })), ['C_BEHAVIOR_CHECK_MISSING']);
  assert.deepEqual(codes(checkCommitCase({ ...commitCase, prompt: 'Make BracketTest pass.' }, receipt)), ['C_PROMPT_NAMES_TEST']);
  assert.deepEqual(codes(checkCommitCase(commitCase, undefined)), ['C_RECEIPT_MISSING']);
});

test('prompts may not leak the product, the commit, or omit the scope', () => {
  assert.deepEqual(codes(checkCommon(declarationCase({ prompt: `Where does Komga call format ${scope}?` }))), ['PROMPT_NAMES_REPOSITORY']);
  assert.deepEqual(codes(checkCommon({ ...commitCase, prompt: 'Redo commit a274669cb7 as a change.' })), ['PROMPT_NAMES_COMMIT']);
  assert.deepEqual(codes(checkCommon(declarationCase({ prompt: 'Which lines call Formatter.format?' }))), ['SCOPE_NOT_STATED']);
  assert.deepEqual(checkCommon({ ...declarationCase(), prompt: `Which Spring beans call format ${scope}?` }), []);
});

test('the catalog must hold 15 D, 5 C and 5 N cases per repository with unique ids', () => {
  const make = (repository, frame, count) => Array.from({ length: count }, (_, index) => ({ id: `${repository}-${frame}-${index}`, repository, frame }));
  const full = ['D', 'C', 'N'].flatMap(frame => make('r1', frame, { D: 15, C: 5, N: 5 }[frame]));
  assert.deepEqual(checkCounts(full), []);
  assert.deepEqual(codes(checkCounts(full.slice(1))), ['COUNT']);
  assert.deepEqual(codes(checkCounts([...full, full[0]])), ['COUNT', 'DUPLICATE_ID']);
});

test('the gate rejects an unknown schema and reports findings across the catalog', () => {
  assert.deepEqual(codes(runGate({ catalog: { schema: 1, cases: [] }, inventory, curated, load: () => undefined }).findings), ['SCHEMA']);
  const result = runGate({ catalog: { schema: 2, cases: [declarationCase()] }, inventory, curated, load: () => evidence() });
  assert.deepEqual(codes(result.findings), ['COUNT', 'COUNT', 'COUNT']);
  assert.equal(result.pass, false);
});

test('a slice skips only the count rule', () => {
  const ok = runGate({ catalog: { schema: 2, cases: [declarationCase()] }, inventory, curated, load: () => evidence(), slice: true });
  assert.deepEqual([ok.pass, ok.slice, ok.findings], [true, true, []]);
  const broken = runGate({ catalog: { schema: 2, cases: [declarationCase()] }, inventory, curated, load: () => evidence({ admitted: false }), slice: true });
  assert.deepEqual(codes(broken.findings), ['D_NOT_ADMITTED']);
});

test('a build-file question needs no search scope', () => {
  const entry = { id: 'n-1', frame: 'N', repository: 'r1', prompt: 'Which file contains the Gradle wrapper version?', expected: ['gradle/wrapper/gradle-wrapper.properties'] };
  assert.deepEqual(checkCommon(entry), []);
});
