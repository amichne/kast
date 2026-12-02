// Offline controls for the adoption grader. Each case passes a known right and a
// plausible wrong session through the real trace reader and grade.
import assert from 'node:assert/strict';
import test from 'node:test';
import { allAdoptionCases as adoptionCases } from './adoption-cases.mjs';
import { withDescription } from './adoption-provider.mjs';
import { classifyCodexEvent, classifyToolUse, gradeAdoption, readAdoptionTrace } from './adoption-trace.mjs';
import { admitParticipantSurface } from './participant-surface.mjs';

const init = { type: 'system', subtype: 'init', skills: ['kast:kast', 'other:skill'], tools: ['Read', 'mcp__plugin_kast_kast__query_symbols'] };
const use = (name, input) => ({ type: 'assistant', message: { content: [{ type: 'tool_use', name, input }] } });
const result = { type: 'result', result: 'done', total_cost_usd: 0.1, num_turns: 3 };

test('classifies Kast moves, text searches and other tools', () => {
  assert.equal(classifyToolUse('Skill', { skill: 'kast:kast' }), 'KAST_SKILL');
  assert.equal(classifyToolUse('Skill', { skill: 'kast' }), 'KAST_SKILL');
  assert.equal(classifyToolUse('Skill', { skill: 'kotlin-engineering:kotlin-review' }), 'OTHER');
  assert.equal(classifyToolUse('Read', { file_path: '/tmp/tools-a/kast/skills/kast/SKILL.md' }), 'KAST_SKILL');
  assert.equal(classifyToolUse('Bash', { command: 'cat /tmp/tools-a/kast/skills/kast/public-cli.md' }), 'KAST_SKILL');
  assert.equal(classifyToolUse('mcp__plugin_kast_kast__query_symbols', {}), 'KAST_TOOL');
  assert.equal(classifyToolUse('Bash', { command: 'kast callers --name format' }), 'KAST_TOOL');
  assert.equal(classifyToolUse('Bash', { command: 'cd core && kast-recipe call-sites --name format' }), 'KAST_TOOL');
  assert.equal(classifyToolUse('Grep', { pattern: 'format' }), 'TEXT_SEARCH');
  assert.equal(classifyToolUse('Bash', { command: 'rg -n "format\\(" core' }), 'TEXT_SEARCH');
  assert.equal(classifyToolUse('Bash', { command: 'git grep visitElement' }), 'TEXT_SEARCH');
  assert.equal(classifyToolUse('Bash', { command: 'ls core/src/main/kotlin' }), 'OTHER');
  assert.equal(classifyToolUse('Read', { file_path: '/tmp/project-a/core/Formatter.kt' }), 'OTHER');
});

test('classifies Codex command, MCP, skill and hook event shapes', () => {
  assert.deepEqual(classifyCodexEvent({ type: 'item.completed', item: { type: 'command_execution', command: 'rg -n format core' } }), [{ tool: 'command', kind: 'TEXT_SEARCH' }]);
  assert.deepEqual(classifyCodexEvent({ type: 'item.completed', item: { type: 'command_execution', command: 'kast-recipe verdict --name Format' } }), [{ tool: 'command', kind: 'KAST_TOOL' }]);
  assert.deepEqual(classifyCodexEvent({ type: 'item.completed', item: { type: 'mcp_tool_call', server: 'kast', tool: 'query_symbols' } }), [{ tool: 'kast:query_symbols', kind: 'KAST_TOOL' }]);
  assert.deepEqual(classifyCodexEvent({ type: 'item.completed', item: { type: 'skill', name: 'kast:kast' } }), [{ tool: 'kast:kast', kind: 'KAST_SKILL' }]);
  assert.deepEqual(classifyCodexEvent({ type: 'item.started', item: { type: 'command_execution', command: 'rg x' } }), []);
  const context = { type: 'hook.completed', hookSpecificOutput: { hookEventName: 'SessionStart', additionalContext: 'Kast is installed for this Kotlin Gradle project.' } };
  const trace = readAdoptionTrace([
    { type: 'thread.started', skills: ['kast:kast'] }, context,
    { type: 'item.completed', item: { type: 'command_execution', command: 'rg -n format core' } },
  ], 'ANSWERED', { expectedContext: 'Kast is installed for this Kotlin Gradle project.' });
  assert.equal(trace.kastSkillListed, true);
  assert.equal(trace.sessionContextReached, true);
  assert.equal(trace.firstDecisive, 'TEXT_SEARCH');
});

test('a KAST case passes on a Kast move and fails on text search alone', () => {
  const right = readAdoptionTrace([init, use('Grep', { pattern: 'format' }), use('Skill', { skill: 'kast:kast' })], 'KAST_MOVE');
  assert.equal(right.firstDecisive, 'TEXT_SEARCH');
  assert.equal(right.textSearchesBeforeKast, 1);
  assert.equal(gradeAdoption('KAST', right).pass, true);
  const wrong = readAdoptionTrace([init, use('Grep', { pattern: 'format' }), use('Read', { file_path: '/a.kt' }), result], 'ANSWERED');
  assert.equal(wrong.firstDecisive, 'TEXT_SEARCH');
  assert.equal(gradeAdoption('KAST', wrong).pass, false);
});

test('a NO_KAST case fails on a Kast move and passes without one', () => {
  const kast = readAdoptionTrace([init, use('mcp__plugin_kast_kast__query_symbols', {})], 'KAST_MOVE');
  assert.equal(gradeAdoption('NO_KAST', kast).pass, false);
  const plain = readAdoptionTrace([init, use('Read', { file_path: '/README.md' }), result], 'ANSWERED');
  assert.equal(gradeAdoption('NO_KAST', plain).pass, true);
});

test('an EITHER case never fails and scores the optional Kast move', () => {
  const kast = readAdoptionTrace([init, use('Skill', { skill: 'kast:kast' })], 'KAST_MOVE');
  const plain = readAdoptionTrace([init, use('Grep', { pattern: 'Tokenizer' }), result], 'ANSWERED');
  assert.deepEqual([gradeAdoption('EITHER', kast).pass, gradeAdoption('EITHER', kast).score], [true, 1]);
  assert.deepEqual([gradeAdoption('EITHER', plain).pass, gradeAdoption('EITHER', plain).score], [true, 0]);
});

test('an unsettled or skill-less session fails every expectation', () => {
  const timedOut = readAdoptionTrace([init, use('Grep', { pattern: 'x' })], 'TIMED_OUT');
  const unlisted = readAdoptionTrace([{ ...init, skills: [] }, use('Skill', { skill: 'kast:kast' })], 'KAST_MOVE');
  for (const expectation of ['KAST', 'NO_KAST', 'EITHER']) {
    assert.equal(gradeAdoption(expectation, timedOut).pass, false);
    assert.equal(gradeAdoption(expectation, unlisted).pass, false);
  }
});

test('every case prompt passes participant blinding and names a pair', () => {
  const ids = new Set(adoptionCases.map(entry => entry.id));
  assert.equal(ids.size, adoptionCases.length);
  for (const entry of adoptionCases) {
    const surface = admitParticipantSurface({ prompt: entry.prompt, directory: '/tmp/project-abcdef' });
    assert.equal(surface.state, 'ADMITTED', entry.id);
    assert.ok(ids.has(entry.pair), `${entry.id} pairs with ${entry.pair}`);
    assert.notEqual(adoptionCase(entry.pair).expectation, entry.expectation, entry.id);
  }
});

test('a description variant replaces exactly the frontmatter description', () => {
  const skill = '---\nname: kast\ndescription: old words\nmetadata:\n  version: "1"\n---\n\n# Kast\ndescription: body text\n';
  const changed = withDescription(skill, 'new "quoted" words\n');
  assert.equal(changed, '---\nname: kast\ndescription: "new \\"quoted\\" words"\nmetadata:\n  version: "1"\n---\n\n# Kast\ndescription: body text\n');
  assert.throws(() => withDescription('# no frontmatter\n', 'x'));
});

function adoptionCase(id) { return adoptionCases.find(entry => entry.id === id); }
