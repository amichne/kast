import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { decide, expectedSets, funnelReport, funnelStage, grounded, lenientAnswer, projectExports, signTestOneSided }
  from './corpus-funnel.mjs';

const ledgers = new URL('./history/campaign-ledgers/', import.meta.url);
const read = name => JSON.parse(readFileSync(new URL(name, ledgers), 'utf8'));

test('uses matching receipt and description for redacted IDs before assigning repeat ordinals', () => {
  const expected = new Map([['one', new Set()], ['two', new Set()]]);
  const row = id => ({
    vars: { caseId: '[REDACTED]', suite: 'suite', model: 'model', arm: 'source', task: 'task ' + id },
    testCase: { description: `suite / ${id} / model / source` },
    response: { output: '[]', metadata: { caseId: id, taskSha256: createHash('sha256').update('task ' + id).digest('hex') } },
  });
  const first = row('one');
  const project = rows => projectExports([{ results: { results: rows } }], expected);
  assert.deepEqual(project([first, row('two'), first]).map(t => [t.caseId, t.ordinal]), [['one', 0], ['one', 1], ['two', 0]]);
  assert.throws(() => project([{ ...first, testCase: row('two').testCase }]), /lacks matching/);
  assert.throws(() => project([{ ...first, vars: { ...first.vars, task: 'changed' } }]), /lacks matching/);
  assert.throws(() => project([row('unregistered')]), /Unknown case identity/);
});

const trial = fields => ({ caseId: 'case', model: 'model', arm: 'kast', ordinal: 0, strict: false, lenient: false,
  termination: 'COMPLETED', error: false, kastCalls: 0, recipeCalls: 0, completeKastCalls: 0, hostRejectedCalls: 0,
  kastToolFailures: 0, semanticReceipts: [], providerResponses: 1, elapsedMillis: 1, totalTokens: 1, peakInput: 1, cost: 0,
  ...fields });

test('the format-insensitive reading accepts wrapped exact sets and rejects altered ones', () => {
  const expected = new Set(['a.kt:1', 'b.kt:2']);
  assert.equal(lenientAnswer('["b.kt:2","a.kt:1"]', expected), true);
  assert.equal(lenientAnswer('```json\n["a.kt:1","b.kt:2"]\n```\nThose are the sites.', expected), true);
  assert.equal(lenientAnswer('["a.kt:1"]', expected), false);
  assert.equal(lenientAnswer('["a.kt:1","b.kt:2","c.kt:3"]', expected), false);
  assert.equal(lenientAnswer('["a.kt:1","a.kt:1","b.kt:2"]', expected), false);
  assert.equal(lenientAnswer('["a.kt:1",2]', expected), false);
  assert.equal(lenientAnswer('no array', expected), false);
});

test('each trial ends at exactly one funnel stage', () => {
  assert.equal(funnelStage(trial({ error: true })), 'ERROR');
  assert.equal(funnelStage(trial({ termination: 'TIMED_OUT', kastCalls: 2, completeKastCalls: 2 })), 'ERROR');
  assert.equal(funnelStage(trial({ kastCalls: null })), 'UNOBSERVED');
  assert.equal(funnelStage(trial({ kastCalls: 1, completeKastCalls: null })), 'UNOBSERVED');
  assert.equal(funnelStage(trial({})), 'NOT_CALLED');
  assert.equal(funnelStage(trial({ recipeCalls: 3 })), 'INCOMPLETE');
  assert.equal(funnelStage(trial({ kastCalls: 1, completeKastCalls: 1 })), 'COMPLETE');
});

test('a grounded answer needs both the exact set and a complete receipt', () => {
  assert.equal(grounded(trial({ lenient: true, kastCalls: 1, completeKastCalls: 1 })), true);
  assert.equal(grounded(trial({ lenient: true })), false);
  assert.equal(grounded(trial({ lenient: true, kastCalls: 1 })), false);
  assert.equal(grounded(trial({ lenient: false, kastCalls: 1, completeKastCalls: 1 })), false);
});

test('the one-sided sign test matches exact binomial tails', () => {
  assert.equal(signTestOneSided(0, 0), 1);
  assert.equal(signTestOneSided(8, 0), 1 / 256);
  assert.ok(Math.abs(signTestOneSided(11, 1) - 13 / 4096) < 1e-9);
  assert.ok(Math.abs(signTestOneSided(3, 6) - 0.91015625) < 1e-9);
  assert.equal(decide(0, 0), 'NO_DISCORDANT_PAIRS');
  assert.equal(decide(8, 0), 'KAST_BETTER');
  assert.equal(decide(0, 8), 'SOURCE_BETTER');
  assert.equal(decide(3, 1), 'NOT_SHOWN');
});

test('an infrastructure pair is listed and kept out of the decision', () => {
  const trials = [
    trial({ ordinal: 0, arm: 'kast', error: true }), trial({ ordinal: 0, arm: 'source', strict: true, lenient: true }),
    trial({ ordinal: 1, arm: 'kast', lenient: true, strict: true, kastCalls: 1, completeKastCalls: 1 }),
    trial({ ordinal: 1, arm: 'source' }),
  ];
  const { perModel } = funnelReport(trials);
  assert.equal(perModel.model.infrastructurePairs.length, 1);
  assert.deepEqual(perModel.model.discordance.lenient.allPairs, { b: 1, c: 1 });
  assert.equal(perModel.model.discordance.lenient.b, 1);
  assert.equal(perModel.model.discordance.lenient.c, 0);
});

test('an arm without its partner stays unpaired and out of the tally', () => {
  const trials = [trial({ arm: 'kast', lenient: true, kastCalls: 1, completeKastCalls: 1 }),
    trial({ ordinal: 1, arm: 'source', lenient: true })];
  const { perModel } = funnelReport(trials);
  assert.equal(perModel.model.pairs, 0);
  assert.equal(perModel.model.unpaired.length, 2);
  assert.deepEqual([perModel.model.discordance.grounded.b, perModel.model.discordance.grounded.c], [0, 0]);
});

test('duplicate identities and unknown cases are rejected', () => {
  assert.throws(() => funnelReport([trial({}), trial({})]), /Duplicate trial identity/);
  assert.throws(() => projectExports([{ results: { results: [{ vars: { caseId: 'nope', model: 'm', arm: 'kast' } }] } }]),
    /Unknown case identity/);
});

test('cost and time are summed only over pairs that both arms answered', () => {
  const trials = [
    trial({ ordinal: 0, arm: 'kast', lenient: true, totalTokens: 10, elapsedMillis: 5, cost: 1 }),
    trial({ ordinal: 0, arm: 'source', lenient: true, totalTokens: 30, elapsedMillis: 7, cost: 3 }),
    trial({ ordinal: 1, arm: 'kast', lenient: true, totalTokens: 1000 }), trial({ ordinal: 1, arm: 'source' }),
  ];
  const { jointlyCorrect } = funnelReport(trials).perModel.model;
  assert.deepEqual(jointlyCorrect, { pairs: 1, kast: { totalTokens: 10, elapsedMillis: 5, cost: 1 },
    source: { totalTokens: 30, elapsedMillis: 7, cost: 3 } });
  const unknown = funnelReport([{ ...trials[0], cost: null }, trials[1]]).perModel.model.jointlyCorrect;
  assert.equal(unknown.kast.cost, null);
});

test('a tool that was not offered counts zero calls, an offered tool without a count stays unobserved', () => {
  const caseId = [...expectedSets().keys()][0];
  const row = (arm, toolNames, toolCounts) => ({ vars: { caseId, model: 'm', arm }, success: false,
    response: { output: '[]', metadata: { permissions: { toolNames }, toolCounts, termination: 'COMPLETED' } } });
  const [notOffered, offered, unknown] = projectExports([{ results: { results: [
    row('kast', ['read_file', 'kast'], { read_file: 2, kast: 1 }),
    row('source', ['read_file', 'kast_recipe'], { read_file: 2 }),
    row('source', undefined, {}),
  ] } }]).sort((left, right) => left.arm.localeCompare(right.arm) || left.ordinal - right.ordinal)
    .map(({ kastCalls, recipeCalls }) => ({ kastCalls, recipeCalls }));
  assert.deepEqual(notOffered, { kastCalls: 1, recipeCalls: 0 });
  assert.deepEqual(offered, { kastCalls: 0, recipeCalls: null });
  assert.deepEqual(unknown, { kastCalls: null, recipeCalls: null });
});

test('the projection of a reduced export matches its independently derived ledger', () => {
  const projected = projectExports([read('export-sample.json')], expectedSets());
  assert.deepEqual(projected, read('export-sample.expected.json').trials);
});

// Expected values come from the campaign journal and the E8 pre-registration, not from this implementation.
// E1b and E7 were tallied over all pairs; E8 registered the format-insensitive grade over admitted pairs as primary.
test('the pinned ledgers reproduce the recorded campaign results', () => {
  const e1b = funnelReport(read('e1b.json').trials).panelTotals;
  assert.deepEqual(e1b.strict.allPairs, { b: 3, c: 6 });
  assert.deepEqual(e1b.lenient.allPairs, { b: 5, c: 7 });

  const e7 = funnelReport(read('e7.json').trials).panelTotals;
  assert.deepEqual(e7.strict.allPairs, { b: 4, c: 8 });
  assert.deepEqual(e7.lenient.allPairs, { b: 5, c: 3 });

  const e8 = funnelReport(read('e8.json').trials);
  assert.deepEqual([e8.panelTotals.lenient.b, e8.panelTotals.lenient.c], [11, 1]);
  assert.ok(Math.abs(e8.panelTotals.lenient.pOneSided - 0.0032) < 1e-4);
  assert.deepEqual([e8.panelTotals.strict.b, e8.panelTotals.strict.c], [11, 2]);
  const luna = e8.perModel['gpt-6-luna'].discordance.lenient;
  assert.deepEqual([luna.b, luna.c, luna.decision], [8, 0, 'KAST_BETTER']);
  const sonnet = e8.perModel['claude-sonnet-5-5'].discordance.lenient;
  assert.deepEqual([sonnet.b, sonnet.c, sonnet.decision], [3, 1, 'NOT_SHOWN']);
  assert.deepEqual([e8.perModel['gpt-6.2-sol'].discordance.lenient.b, e8.perModel['gpt-6.2-sol'].discordance.lenient.c], [0, 0]);
});

test('pinned ledgers carry no answers, tasks, paths, or transcript identifiers', () => {
  const allowed = new Set(['caseId', 'model', 'arm', 'ordinal', 'strict', 'lenient', 'termination', 'error', 'kastCalls',
    'recipeCalls', 'completeKastCalls', 'hostRejectedCalls', 'kastToolFailures', 'semanticReceipts', 'providerResponses',
    'elapsedMillis', 'totalTokens', 'peakInput', 'cost']);
  for (const name of ['e1b.json', 'e7.json', 'e8.json']) {
    const text = readFileSync(new URL(name, ledgers), 'utf8');
    assert.doesNotMatch(text, /\/Users\/|\/private\/|resp_|https?:/, name);
    for (const row of JSON.parse(text).trials) assert.deepEqual(Object.keys(row).filter(key => !allowed.has(key)), [], name);
  }
});
