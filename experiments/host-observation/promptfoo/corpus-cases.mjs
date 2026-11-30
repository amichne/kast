import { readFileSync } from 'node:fs';

export const workspaces = ['ktfmt', 'coroutines', 'spring'];
// Held-out suites reuse a workspace pin. ktfmt-shared, ktfmt-implicit and spring-shared hold call-site
// questions whose expected sets come from javap invokes of a separate compile, not from Kast.
const heldOut = Object.freeze({
  'spring-holdout': 'spring', 'ktfmt-shared': 'ktfmt', 'ktfmt-implicit': 'ktfmt', 'spring-shared': 'spring',
  'spring-localized': 'spring', 'coroutines-fanout': 'coroutines', 'coroutines-jvm-resolution': 'coroutines',
  'ktfmt-library-overloads': 'ktfmt',
  'spring-whole': 'spring', 'spring-repository': 'spring', 'spring-operators': 'spring',
  'spring-transfer': 'spring', 'spring-callerscope': 'spring', 'spring-dual': 'spring', 'spring-receiver': 'spring',
  'ktfmt-receiver-overloads': 'ktfmt', 'ktfmt-distinct-lines': 'ktfmt',
  'ktfmt-distinct-strings': 'ktfmt', 'ktfmt-psi-ref-recovery': 'ktfmt',
  'coroutines-atomic-overloads': 'coroutines', 'coroutines-atomic-source-sets': 'coroutines',
  'ktfmt-java-overload-signatures': 'ktfmt', 'ktfmt-psi-direct-properties': 'ktfmt',
  'ktfmt-jdk-append': 'ktfmt', 'ktfmt-stdlib-fresh-receivers': 'ktfmt',
});
export const suites = [...workspaces, ...Object.keys(heldOut)];
const delegateProviders = Object.freeze({
  'gpt-6-luna': 'openai-codex', 'gpt-6.1-terra': 'openai-codex', 'gpt-6.2-sol': 'openai-codex',
  'claude-sonnet-5-5': 'claude-code',
});
export const delegateModels = Object.keys(delegateProviders);
export function delegatePiModel(model) {
  const provider = Object.hasOwn(delegateProviders, model) ? delegateProviders[model] : undefined;
  if (!provider) throw Error('Unknown delegate model');
  return provider + '/' + model;
}

const read = name => JSON.parse(readFileSync(new URL(name, import.meta.url), 'utf8'));

export function casesForSuite(suite) {
  if (!suites.includes(suite)) throw Error('Unknown corpus suite');
  const workspace = Object.hasOwn(heldOut, suite) ? heldOut[suite] : suite;
  const corpus = read('./' + workspace + '.cases.json');
  if (workspace !== corpus.workspace) throw Error('Corpus workspace mismatch');
  const tasks = suite === 'spring-holdout' ? [read('./spring-holdout.json')]
    : Object.hasOwn(heldOut, suite) ? read('./' + suite + '.json').cases : corpus.cases;
  return tasks.map(task => ({ ...task, workspace, suite, repository: corpus.repository, revision: corpus.revision }));
}
