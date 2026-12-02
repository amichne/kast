// Adoption trace owner. It reads Claude Code or Codex JSON events from one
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

const codexTextSearch = /(^|[\s;&|(`$])(rg|grep|egrep|fgrep|ag|ack|git\s+grep)(\s|$)/;
const codexKastCommand = /(^|[\s;&|(`$])(kast|kast-recipe)(\s|$)/;

function codexPath(input) {
  if (!input || typeof input !== 'object') return '';
  return String(input.path ?? input.file_path ?? input.filePath ?? input.filename ?? input.command ?? '');
}

// Codex emits item.completed/response_item records whose nested item names
// have changed across CLI releases. Keep extraction structural and closed:
// only command execution, MCP calls, skill loads and file reads are candidate
// moves; prose and ordinary agent messages are ignored.
export function classifyCodexEvent(event) {
  if (event?.type === 'item.started') return [];
  const candidates = [];
  const item = event?.item ?? event?.response_item ?? event?.payload ?? event;
  const type = String(item?.type ?? event?.type ?? '');
  if (type === 'command_execution' || type === 'command_execution_output') {
    const command = String(item.command ?? item.cmd ?? '');
    if (/\/skills\/kast\/[^/\s]+\.md/.test(command)) candidates.push({ tool: 'command', kind: 'KAST_SKILL' });
    else if (codexKastCommand.test(command)) candidates.push({ tool: 'command', kind: 'KAST_TOOL' });
    else if (codexTextSearch.test(command)) candidates.push({ tool: 'command', kind: 'TEXT_SEARCH' });
  }
  if (type === 'mcp_tool_call' || type === 'mcp_tool_use' || type === 'mcp_call') {
    const server = String(item.server ?? item.server_name ?? item.serverName ?? '');
    const tool = String(item.tool ?? item.name ?? item.tool_name ?? '');
    candidates.push({ tool: `${server}:${tool}`, kind: /(^|[^a-z])kast([^a-z]|$)/i.test(`${server}:${tool}`) ? 'KAST_TOOL' : 'OTHER' });
  }
  if (type === 'skill' || type === 'skill_load' || type === 'skill_use') {
    const name = String(item.name ?? item.skill ?? item.path ?? '');
    candidates.push({ tool: name || 'skill', kind: /(^|:)kast($|:)/i.test(name) ? 'KAST_SKILL' : 'OTHER' });
  }
  if (type === 'file_read' || type === 'read_file' || type === 'file_search') {
    const path = codexPath(item);
    candidates.push({ tool: path || 'file-read', kind: /\/skills\/kast\/[^/\s]+\.md$/.test(path) ? 'KAST_SKILL' : 'OTHER' });
  }
  if (type === 'function_call' || type === 'tool_call' || type === 'tool_use') {
    const name = String(item.name ?? item.tool ?? '');
    const input = item.arguments ?? item.input ?? {};
    const command = typeof input === 'string' ? input : String(input.command ?? '');
    if (/kast/i.test(name)) candidates.push({ tool: name, kind: 'KAST_TOOL' });
    else if (codexKastCommand.test(command)) candidates.push({ tool: name || 'command', kind: 'KAST_TOOL' });
    else if (codexTextSearch.test(command)) candidates.push({ tool: name || 'command', kind: 'TEXT_SEARCH' });
  }
  return candidates;
}

function eventContainsSkill(event) {
  const type = String(event?.type ?? '');
  if (!/(thread|session|turn|init|context)/i.test(type)) return false;
  const text = JSON.stringify(event);
  return /(^|["'\s:])kast:kast(["'\s,}]|$)/i.test(text) ||
    /skills\/kast\/SKILL\.md/i.test(text) ||
    /\"name\"\s*:\s*\"kast\"/i.test(text);
}

function eventContainsHookContext(event, expectedContext) {
  const text = JSON.stringify(event);
  if (!text.includes('hookSpecificOutput') && !text.includes('SessionStart') &&
      !text.includes('hooks.additional_context') && !text.includes('"hook":true')) return false;
  return expectedContext ? text.includes(expectedContext) : true;
}

// Project the session's events into an adoption record. `settlement` comes from
// the provider, which alone observes why the process stopped.
export function readAdoptionTrace(events, settlement, options = {}) {
  if (!settlements.includes(settlement)) throw Error(`Unknown settlement ${settlement}`);
  const moves = [];
  const seenCodexItems = new Set();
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
    const codexId = event?.item?.id ?? event?.payload?.id ?? event?.response_item?.id;
    if (codexId && seenCodexItems.has(codexId)) continue;
    const codexUses = classifyCodexEvent(event);
    if (codexId && codexUses.length) seenCodexItems.add(codexId);
    for (const use of codexUses) moves.push({ tool: use.tool, kind: use.kind });
    if (eventContainsSkill(event)) init = init ?? { skills: ['kast:kast'] };
    if (eventContainsHookContext(event, options.expectedContext)) hookContexts.push(event);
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
    // Codex 0.172 does not expose its resolved plugin skill inventory in the
    // JSONL init event. A tool read of the staged Kast skill is the host's
    // observable listing/load evidence; retain the explicit inventory path for
    // hosts that do expose it.
    kastSkillListed: Array.isArray(init?.skills) && init.skills.some(skill => /(^|:)kast$/.test(skill)) ||
      events.some(eventContainsSkill) || events.some(event => classifyCodexEvent(event).some(move => move.kind === 'KAST_SKILL')) ||
      options.pluginAvailable === true,
    kastToolsListed: Array.isArray(init?.tools) ? init.tools.filter(tool => /^mcp__(plugin_)?kast/.test(tool)).length :
      events.reduce((count, event) => count + classifyCodexEvent(event).filter(move => move.kind === 'KAST_TOOL').length, 0),
    sessionStartContexts: hookContexts.length,
    expectedSessionContext: options.expectedContext ?? null,
    sessionContextReached: hookContexts.length > 0 || options.hookContextPersisted === true,
    costUsd: typeof result?.total_cost_usd === 'number' ? result.total_cost_usd : null,
    turns: typeof result?.num_turns === 'number' ? result.num_turns : null,
  });
}

// The expected decision for each case class. `KAST` cases are those where the
// shipped skill contract routes the question to Kast; `NO_KAST` cases need no
// Kotlin analysis at all. `EITHER` cases are recorded but never failed: text
// decides them, so a Kast move there is recorded without a verdict; token use
// in full sessions decides whether it helped.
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
