// Classifies each corpus trial by the stage where it ended and compares paired arms per model.
// Projection keeps only counts, receipt flags and costs; answers, tasks, paths and transcripts stay out.
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { basename, dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const catalogFiles = ['ktfmt.cases.json', 'coroutines.cases.json', 'spring.cases.json', 'spring-holdout.json',
  'ktfmt-shared.json', 'ktfmt-implicit.json', 'spring-shared.json', 'spring-localized.json',
  'coroutines-fanout.json', 'coroutines-jvm-resolution.json', 'ktfmt-library-overloads.json',
  'spring-whole.json', 'spring-repository.json', 'spring-operators.json',
  'spring-transfer.json', 'spring-callerscope.json', 'spring-dual.json', 'spring-receiver.json',
  'ktfmt-receiver-overloads.json', 'ktfmt-distinct-lines.json', 'ktfmt-distinct-strings.json',
  'ktfmt-psi-ref-recovery.json', 'coroutines-atomic-overloads.json', 'coroutines-atomic-source-sets.json',
  'ktfmt-java-overload-signatures.json', 'ktfmt-psi-direct-properties.json', 'ktfmt-jdk-append.json',
  'ktfmt-stdlib-fresh-receivers.json'];

export const stages = Object.freeze(['ERROR', 'UNOBSERVED', 'NOT_CALLED', 'INCOMPLETE', 'COMPLETE']);
export const metrics = Object.freeze(['grounded', 'strict', 'lenient']);

export function expectedSets(directory = here) {
  const sets = new Map();
  for (const name of catalogFiles) {
    const document = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    for (const task of document.cases ?? [document]) sets.set(task.id, new Set(task.expected));
  }
  return sets;
}

const countOrNull = value => Number.isSafeInteger(value) && value >= 0 ? value : null;
const numberOrNull = value => typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : null;

// Format-insensitive check: the first bracketed span of the reply, as a duplicate-free set of strings.
export function lenientAnswer(output, expected) {
  const match = /\[.*\]/s.exec(typeof output === 'string' ? output : '');
  if (!match) return false;
  let items;
  try { items = JSON.parse(match[0]); } catch { return false; }
  return Array.isArray(items) && items.every(item => typeof item === 'string') &&
    new Set(items).size === items.length && items.length === expected.size && items.every(item => expected.has(item));
}

function projectRow(row, caseId, expected, ordinal) {
  const { model, arm } = row.vars ?? {};
  if (!expected.has(caseId)) throw Error('Unknown case identity: ' + caseId);
  if (!['source', 'kast'].includes(arm)) throw Error('Unknown arm: ' + arm);
  const response = row.response ?? {};
  const metadata = response.metadata ?? {};
  const counts = metadata.toolCounts;
  const offered = Array.isArray(metadata.permissions?.toolNames) ? new Set(metadata.permissions.toolNames) : null;
  // A tool that was not offered was called zero times. An offered tool without a count is unobserved.
  const calls = tool => counts && Object.hasOwn(counts, tool) ? countOrNull(counts[tool]) :
    offered && !offered.has(tool) ? 0 : null;
  const kastTools = new Set(['kast', 'kast_recipe']);
  const failures = Array.isArray(metadata.toolFailures) ? metadata.toolFailures : null;
  const receipts = Array.isArray(metadata.semanticReceipts) ? metadata.semanticReceipts : null;
  return {
    caseId, model, arm, ordinal,
    strict: row.success === true,
    lenient: lenientAnswer(String(response.output ?? ''), expected.get(caseId)),
    termination: typeof metadata.termination === 'string' ? metadata.termination : null,
    error: Boolean(response.error) && !String(metadata.grade?.reason ?? '').includes('Answer differs'),
    kastCalls: calls('kast'),
    recipeCalls: calls('kast_recipe'),
    completeKastCalls: countOrNull(metadata.completeKastCalls),
    hostRejectedCalls: countOrNull(metadata.hostRejectedCalls),
    kastToolFailures: failures ? failures.filter(failure => kastTools.has(failure?.tool)).length : null,
    semanticReceipts: receipts ? receipts.map(receipt => ({ kind: receipt.kind ?? null, command: receipt.command ?? null,
      complete: receipt.complete === true, excludedCallbackCalls: countOrNull(receipt.excludedCallbackCalls) })) : null,
    providerResponses: countOrNull(metadata.providerResponses),
    elapsedMillis: numberOrNull(metadata.elapsedMillis),
    totalTokens: countOrNull(response.tokenUsage?.total),
    peakInput: countOrNull(metadata.context?.input?.peak),
    cost: numberOrNull(response.cost),
  };
}

const trialKey = trial => JSON.stringify([trial.caseId, trial.model, trial.arm, trial.ordinal]);
const order = (left, right) => ['caseId', 'model', 'arm'].map(key => left[key].localeCompare(right[key]))
  .find(value => value !== 0) ?? left.ordinal - right.ordinal;

// Ordinals count trials per case, model and arm in export order, across exports in the order given.
export function projectExports(exports, expected = expectedSets()) {
  const seen = new Map();
  const trials = exports.flatMap(exported => (exported.results?.results ?? []).map(row => {
    let caseId = row.vars?.caseId;
    if (caseId === '[REDACTED]') {
      const { suite, model, arm, task } = row.vars;
      const receipt = row.response?.metadata;
      const description = [suite, receipt?.caseId, model, arm].join(' / ');
      if (typeof task !== 'string' || row.testCase?.description !== description ||
          receipt?.taskSha256 !== createHash('sha256').update(task).digest('hex')) {
        throw Error('Redacted case identity lacks matching receipt and test description');
      }
      caseId = receipt.caseId;
    }
    const identity = JSON.stringify([caseId, row.vars?.model, row.vars?.arm]);
    const ordinal = seen.get(identity) ?? 0;
    seen.set(identity, ordinal + 1);
    return projectRow(row, caseId, expected, ordinal);
  }));
  return trials.sort(order);
}

export function funnelStage(trial) {
  if (trial.error || (trial.termination !== null && trial.termination !== 'COMPLETED')) return 'ERROR';
  if (trial.kastCalls === null || trial.recipeCalls === null) return 'UNOBSERVED';
  if (trial.kastCalls + trial.recipeCalls === 0) return 'NOT_CALLED';
  if (trial.completeKastCalls === null) return 'UNOBSERVED';
  return trial.completeKastCalls > 0 ? 'COMPLETE' : 'INCOMPLETE';
}

// A grounded answer has the exact expected set, read format-insensitively, and at least one complete Kast receipt.
// The source arm has no receipts, so its grounded comparison uses the same exact-set reading alone.
export const grounded = trial => trial.lenient && funnelStage(trial) === 'COMPLETE';

const solved = (trial, metric) => metric === 'grounded' ? trial.arm === 'kast' ? grounded(trial) : trial.lenient : trial[metric];
const infrastructure = ({ kast, source }) => funnelStage(kast) === 'ERROR' || funnelStage(source) === 'ERROR';

// P(X >= b) for X ~ Binomial(b + c, 1/2): the one-sided exact sign test that Kast wins more discordant pairs.
export function signTestOneSided(b, c) {
  const n = b + c;
  if (n === 0) return 1;
  let total = 0n;
  let term = 1n;
  for (let k = 0; k <= n; k++) {
    if (k >= b) total += term;
    term = term * BigInt(n - k) / BigInt(k + 1);
  }
  return Number(total * 1_000_000_000_000n / (1n << BigInt(n))) / 1e12;
}

export function decide(b, c, alpha = 0.05) {
  if (b + c === 0) return 'NO_DISCORDANT_PAIRS';
  return signTestOneSided(b, c) < alpha ? 'KAST_BETTER' : signTestOneSided(c, b) < alpha ? 'SOURCE_BETTER' : 'NOT_SHOWN';
}

function pairs(trials) {
  const byKey = new Map(trials.map(trial => [trialKey(trial), trial]));
  if (byKey.size !== trials.length) throw Error('Duplicate trial identity');
  const paired = [];
  const unpaired = [];
  for (const kast of trials.filter(trial => trial.arm === 'kast')) {
    const source = byKey.get(trialKey({ ...kast, arm: 'source' }));
    if (source) paired.push({ kast, source }); else unpaired.push(trialKey(kast));
  }
  for (const source of trials.filter(trial => trial.arm === 'source')) {
    if (!byKey.has(trialKey({ ...source, arm: 'kast' }))) unpaired.push(trialKey(source));
  }
  return { paired, unpaired };
}

function sumOrNull(values) {
  return values.some(value => value === null) ? null : values.reduce((sum, value) => sum + value, 0);
}

function jointlyCorrect(paired) {
  const both = paired.filter(({ kast, source }) => kast.lenient && source.lenient);
  const totals = arm => ({ totalTokens: sumOrNull(both.map(pair => pair[arm].totalTokens)),
    elapsedMillis: sumOrNull(both.map(pair => pair[arm].elapsedMillis)), cost: sumOrNull(both.map(pair => pair[arm].cost)) });
  return { pairs: both.length, source: totals('source'), kast: totals('kast') };
}

function funnel(trials) {
  const kast = trials.filter(trial => trial.arm === 'kast');
  const cells = Object.fromEntries(stages.map(stage => [stage, { correct: 0, wrong: 0 }]));
  for (const trial of kast) cells[funnelStage(trial)][trial.lenient ? 'correct' : 'wrong']++;
  const completeWrong = kast.filter(trial => funnelStage(trial) === 'COMPLETE' && !trial.lenient);
  return { trials: kast.length, grounded: kast.filter(grounded).length, stages: cells,
    completeWrongWithExcludedCallbacks: completeWrong.filter(trial =>
      trial.semanticReceipts?.some(receipt => (receipt.excludedCallbackCalls ?? 0) > 0)).length };
}

function tally(paired, metric) {
  const b = paired.filter(({ kast, source }) => solved(kast, metric) && !solved(source, metric)).length;
  const c = paired.filter(({ kast, source }) => solved(source, metric) && !solved(kast, metric)).length;
  return { b, c };
}

// Decisions use admitted pairs only. A pair with an ERROR trial on either arm measures the harness, not the product;
// it stays visible by count and identity, and `allPairs` keeps the tally that counts it as a failure.
function discordance(paired, metric) {
  const { b, c } = tally(paired.filter(pair => !infrastructure(pair)), metric);
  return { b, c, pOneSided: signTestOneSided(b, c), decision: decide(b, c), allPairs: tally(paired, metric) };
}

const sumAcross = (models, perModel, metric, pick) => ['b', 'c'].map(side =>
  models.reduce((sum, model) => sum + pick(perModel[model].discordance[metric])[side], 0));

// Decisions are per model. The panel row sums discordant pairs for comparison with recorded totals only.
export function funnelReport(trials) {
  const models = [...new Set(trials.map(trial => trial.model))].sort();
  const perModel = Object.fromEntries(models.map(model => {
    const own = trials.filter(trial => trial.model === model);
    const { paired, unpaired } = pairs(own);
    return [model, { pairs: paired.length, unpaired,
      infrastructurePairs: paired.filter(infrastructure).map(({ kast }) => trialKey({ ...kast, arm: 'pair' })),
      funnel: funnel(own),
      discordance: Object.fromEntries(metrics.map(metric => [metric, discordance(paired, metric)])),
      jointlyCorrect: jointlyCorrect(paired) }];
  }));
  const panel = Object.fromEntries(metrics.map(metric => {
    const [b, c] = sumAcross(models, perModel, metric, value => value);
    const [allB, allC] = sumAcross(models, perModel, metric, value => value.allPairs);
    return [metric, { b, c, pOneSided: signTestOneSided(b, c), allPairs: { b: allB, c: allC } }];
  }));
  return { schemaVersion: 1, perModel, panelTotals: { use: 'comparison with recorded totals; not a decision', ...panel } };
}

const digest = bytes => createHash('sha256').update(bytes).digest('hex');

export function ledger(experiment, files, expected = expectedSets()) {
  const read = files.map(file => ({ file, bytes: readFileSync(file) }));
  const exports = read.map(({ bytes }) => JSON.parse(bytes));
  return { schemaVersion: 1, experiment,
    sources: read.map(({ file, bytes }, index) => ({ file: basename(file), evalId: exports[index].evalId ?? null,
      sha256: digest(bytes), rows: exports[index].results?.results?.length ?? 0 })),
    trials: projectExports(exports, expected) };
}

function trialsFrom(file) {
  const document = JSON.parse(readFileSync(file, 'utf8'));
  return document.schemaVersion === 1 && Array.isArray(document.trials) ? document.trials : projectExports([document]);
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  const [command, ...arguments_] = process.argv.slice(2);
  const outputAt = arguments_.indexOf('--output');
  const output = outputAt >= 0 ? arguments_[outputAt + 1] : null;
  const rest = outputAt >= 0 ? arguments_.filter((_, index) => index !== outputAt && index !== outputAt + 1) : arguments_;
  const emit = document => {
    const text = JSON.stringify(document, null, 2) + '\n';
    if (output) writeFileSync(output, text); else process.stdout.write(text);
  };
  if (outputAt >= 0 && !output) throw Error('--output needs a file path');
  if (command === 'ledger' && rest.length >= 2) emit(ledger(rest[0], rest.slice(1)));
  else if (command === 'report' && rest.length >= 1) emit(funnelReport(rest.flatMap(trialsFrom).sort(order)));
  else {
    throw Error('Usage: node corpus-funnel.mjs ledger EXPERIMENT EXPORT.json [...] [--output FILE]' +
      ' | report LEDGER_OR_EXPORT.json [...] [--output FILE]');
  }
}
