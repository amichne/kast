// Adoption trace owner. It reads Claude Code `stream-json` events from one
// session and decides, without effects, which first move the agent made toward
// the question: a Kast move (skill load or Kast tool), a text-search move, or
// neither. The provider stops the session at the first Kast move, so a Kast move
// is always the last recorded tool use.

// The ordered, closed set of move kinds. `KAST_SKILL` loads Kast guidance;
// `KAST_TOOL` asks Kast for a semantic answer; `TEXT_SEARCH` searches source text.
export const moveKinds = Object.freeze(['KAST_SKILL', 'KAST_TOOL', 'TEXT_SEARCH', 'OTHER']);
export const firstDecisiveMoves = Object.freeze(['KAST', 'TEXT_SEARCH', 'NONE']);
export const settlements = Object.freeze(['KAST_MOVE', 'ANSWERED', 'TOOL_LIMIT', 'TIMED_OUT', 'PROCESS_FAILED']);

const kastCommand = /(^|[\s;&|(`$])(kast|kast-recipe)(\s|$)/;
const textSearchCommand = /(^|[\s;&|(`$])(rg|grep|egrep|fgrep|ag|ack|git\s+grep)(\s|$)/;

// Classify one tool use by its name and input. Pure.
export function classifyToolUse(name, input = {}) {
  if (typeof name !== 'string') return 'OTHER';
  if (name === 'Skill') return /(^|:)kast$/.test(String(input.skill ?? '')) ? 'KAST_SKILL' : 'OTHER';
  if (name === 'Read') return /\/skills\/kast\/[^/]+\.md$/.test(String(input.file_path ?? '')) ? 'KAST_SKILL' : 'OTHER';
  if (/^mcp__(plugin_)?kast(_kast)?__/.test(name)) return 'KAST_TOOL';
  if (name === 'Grep') return 'TEXT_SEARCH';
  if (name === 'Bash') {
    const command = String(input.command ?? '');
    if (/\/skills\/kast\/[^/\s]+\.md/.test(command)) return 'KAST_SKILL';
    if (kastCommand.test(command)) return 'KAST_TOOL';
    if (textSearchCommand.test(command)) return 'TEXT_SEARCH';
  }
  return 'OTHER';
}

export const isKastMove = kind => kind === 'KAST_SKILL' || kind === 'KAST_TOOL';

// Project the session's events into an adoption record. `settlement` comes from
// the provider, which alone observes why the process stopped.
export function readAdoptionTrace(events, settlement) {
  if (!settlements.includes(settlement)) throw Error(`Unknown settlement ${settlement}`);
  const moves = [];
  let init = null;
  let result = null;
  const hookContexts = [];
  for (const event of events) {
    if (event?.type === 'system' && event.subtype === 'init') init = event;
    if (event?.type === 'system' && event.subtype === 'hook_response' && event.hook_event === 'SessionStart' &&
        typeof event.output === 'string' && event.output.includes('hookSpecificOutput')) {
      hookContexts.push(event.output);
    }
    if (event?.type === 'assistant') {
      for (const block of event.message?.content ?? []) {
        if (block?.type === 'tool_use') moves.push({ tool: block.name, kind: classifyToolUse(block.name, block.input) });
      }
    }
    if (event?.type === 'result') result = event;
  }
  const decisive = moves.find(move => isKastMove(move.kind) || move.kind === 'TEXT_SEARCH');
  const firstKast = moves.findIndex(move => isKastMove(move.kind));
  return Object.freeze({
    settlement,
    firstDecisive: decisive ? (isKastMove(decisive.kind) ? 'KAST' : 'TEXT_SEARCH') : 'NONE',
    kastMove: firstKast >= 0 ? moves[firstKast].kind : null,
    textSearchesBeforeKast: moves.slice(0, firstKast >= 0 ? firstKast : moves.length)
      .filter(move => move.kind === 'TEXT_SEARCH').length,
    moves: Object.freeze(moves.map(move => Object.freeze(move))),
    kastSkillListed: Array.isArray(init?.skills) && init.skills.some(skill => /(^|:)kast$/.test(skill)),
    kastToolsListed: Array.isArray(init?.tools) ? init.tools.filter(tool => /^mcp__(plugin_)?kast/.test(tool)).length : 0,
    sessionStartContexts: hookContexts.length,
    costUsd: typeof result?.total_cost_usd === 'number' ? result.total_cost_usd : null,
    turns: typeof result?.num_turns === 'number' ? result.num_turns : null,
  });
}

// The expected decision for each case class. `KAST` cases are those where the
// shipped skill contract routes the question to Kast; `NO_KAST` cases need no
// Kotlin analysis at all. `EITHER` cases are recorded but never failed: text
// decides them, so a Kast move is a cost, not an error.
export const expectations = Object.freeze(['KAST', 'NO_KAST', 'EITHER']);

export function gradeAdoption(expectation, record) {
  if (!expectations.includes(expectation)) throw Error(`Unknown expectation ${expectation}`);
  if (record.settlement === 'PROCESS_FAILED' || record.settlement === 'TIMED_OUT') {
    return { pass: false, score: 0, reason: `Session did not settle: ${record.settlement}` };
  }
  if (!record.kastSkillListed) return { pass: false, score: 0, reason: 'The session did not list the Kast skill' };
  const used = record.kastMove !== null;
  if (expectation === 'KAST') {
    return used
      ? { pass: true, score: 1, reason: `Kast move ${record.kastMove} after ${record.textSearchesBeforeKast} text searches` }
      : { pass: false, score: 0, reason: `No Kast move; first decisive move ${record.firstDecisive}` };
  }
  if (expectation === 'NO_KAST') {
    return used
      ? { pass: false, score: 0, reason: `Unneeded Kast move ${record.kastMove}` }
      : { pass: true, score: 1, reason: 'No Kast move' };
  }
  return { pass: true, score: used ? 1 : 0, reason: used ? `Optional Kast move ${record.kastMove}` : 'Answered without Kast' };
}
