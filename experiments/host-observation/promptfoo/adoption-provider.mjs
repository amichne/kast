// Adoption provider. One call runs one real Claude Code session in a disposable
// copy of the pinned fixture, with a copy of the installed Kast plugin that
// carries the selected variant's description, skill body or session context.
// The installed plugin is disabled for that session only. The session stops at
// its first Kast move; the MCP proxy refuses every Kast tool call.
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync } from 'node:fs';
import { cp, mkdtemp, readFile, realpath, rm, writeFile } from 'node:fs/promises';
import { homedir, tmpdir } from 'node:os';
import { join } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import { adoptionCase } from './adoption-cases.mjs';
import { classifyToolUse, isKastMove, readAdoptionTrace } from './adoption-trace.mjs';
import { admitParticipantSurface, createParticipantDirectory } from './participant-surface.mjs';

const proxy = fileURLToPath(new URL('./adoption-mcp-proxy.mjs', import.meta.url));
const variantsRoot = fileURLToPath(new URL('./adoption-variants/', import.meta.url));
const installedPlugin = process.env.KAST_ADOPTION_PLUGIN ??
  join(homedir(), '.local/share/kast/installation/share/kast/agent-tools/compositions/mcp/plugins/kast');
const model = process.env.KAST_ADOPTION_MODEL ?? 'claude-sonnet-5-5';
const toolLimit = Number(process.env.KAST_ADOPTION_TOOL_LIMIT ?? 8);
const timeoutMillis = Number(process.env.KAST_ADOPTION_TIMEOUT_MS ?? 300000);
const sha256 = text => createHash('sha256').update(text).digest('hex');

const allowedTools = ['Read', 'Grep', 'Glob', 'Edit', 'Bash(rg:*)', 'Bash(grep:*)', 'Bash(find:*)', 'Bash(ls:*)',
  'Bash(cat:*)', 'Bash(sed:*)', 'Bash(head:*)', 'Bash(wc:*)'];
const disallowedTools = ['Bash(kast:*)', 'Bash(kast-recipe:*)'];

function run(command, args, options = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { stdio: ['ignore', 'ignore', 'pipe'], ...options });
    let stderr = '';
    child.stderr?.on('data', chunk => { stderr += chunk; });
    child.on('error', reject);
    child.on('exit', code => (code === 0 ? resolve() : reject(Error(`${command} exited ${code}: ${stderr.slice(0, 400)}`))));
  });
}

// Replace the frontmatter description with one physical line.
export function withDescription(skill, description) {
  const line = `description: ${JSON.stringify(description.trim())}`;
  if (!/^---\n[\s\S]*?\ndescription: .*\n[\s\S]*?---\n/.test(skill)) throw Error('Skill frontmatter has no description');
  return skill.replace(/^(---\n[\s\S]*?\n)description: .*\n/, `$1${line}\n`);
}

async function readVariant(name) {
  if (!/^[a-z0-9-]+$/.test(name)) throw Error(`Invalid variant name ${name}`);
  if (name === 'baseline') return { name, files: {} };
  const root = join(variantsRoot, name);
  if (!existsSync(root)) throw Error(`Unknown variant ${name}`);
  const files = {};
  for (const file of ['description.txt', 'SKILL.md', 'session-context.txt']) {
    if (existsSync(join(root, file))) files[file] = await readFile(join(root, file), 'utf8');
  }
  if (!Object.keys(files).length) throw Error(`Variant ${name} changes nothing`);
  return { name, files };
}

async function stagePlugin(variant) {
  const tools = await realpath(await mkdtemp(join(tmpdir(), 'tools-')));
  const plugin = join(tools, 'kast');
  await cp(installedPlugin, plugin, { recursive: true });
  const skillPath = join(plugin, 'skills/kast/SKILL.md');
  let skill = variant.files['SKILL.md'] ?? await readFile(skillPath, 'utf8');
  if (variant.files['description.txt']) skill = withDescription(skill, variant.files['description.txt']);
  await writeFile(skillPath, skill);
  if (variant.files['session-context.txt']) {
    const reply = join(plugin, 'hooks/session-context.json');
    await writeFile(reply, JSON.stringify({
      hookSpecificOutput: { hookEventName: 'SessionStart', additionalContext: variant.files['session-context.txt'].trim() },
    }));
    await writeFile(join(plugin, 'hooks/hooks.json'), JSON.stringify({
      hooks: { SessionStart: [{ hooks: [{ type: 'command', command: `cat '${reply}'`, timeout: 10 }] }] },
    }));
  }
  await writeFile(join(plugin, '.mcp.json'), JSON.stringify({
    mcpServers: { kast: { command: '/bin/bash', args: ['-c',
      `PATH="\${HOME}/.local/bin:\${PATH}" exec node '${proxy}' kast --internal-entrypoint=mcp`] } },
  }));
  return { tools, plugin, skillSha256: sha256(skill) };
}

function runSession({ directory, plugin, prompt }) {
  return new Promise(resolve => {
    const args = ['-p', prompt, '--model', model, '--output-format', 'stream-json', '--verbose',
      '--max-turns', String(toolLimit + 2), '--settings', JSON.stringify({ enabledPlugins: { 'kast@kast': false } }),
      '--plugin-dir', plugin, '--allowedTools', ...allowedTools, '--disallowedTools', ...disallowedTools];
    const environment = { ...process.env };
    delete environment.CLAUDECODE;
    const child = spawn(process.env.KAST_ADOPTION_CLAUDE ?? 'claude', args,
      { cwd: directory, env: environment, stdio: ['ignore', 'pipe', 'ignore'] });
    const events = [];
    let settlement = null;
    let toolUses = 0;
    const stop = reason => { if (!settlement) { settlement = reason; child.kill('SIGKILL'); } };
    const timer = setTimeout(() => stop('TIMED_OUT'), timeoutMillis);
    createInterface({ input: child.stdout }).on('line', line => {
      let event;
      try { event = JSON.parse(line); } catch { return; }
      events.push(event);
      if (event.type === 'assistant') {
        for (const block of event.message?.content ?? []) {
          if (block?.type !== 'tool_use') continue;
          toolUses += 1;
          if (isKastMove(classifyToolUse(block.name, block.input))) stop('KAST_MOVE');
          else if (toolUses >= toolLimit) stop('TOOL_LIMIT');
        }
      }
      if (event.type === 'result' && !settlement) settlement = 'ANSWERED';
    });
    child.on('exit', () => {
      clearTimeout(timer);
      resolve({ events, settlement: settlement ?? 'PROCESS_FAILED' });
    });
    child.on('error', () => { clearTimeout(timer); resolve({ events, settlement: 'PROCESS_FAILED' }); });
  });
}

export default class AdoptionProvider {
  id() { return `kast-adoption:${model}`; }

  async callApi(_prompt, { vars: { caseId, variant = 'baseline' } }) {
    const entry = adoptionCase(caseId);
    const root = process.env.KAST_ADOPTION_FIXTURES;
    const fixture = root && join(root, entry.repository);
    if (!fixture || !['settings.gradle.kts', 'settings.gradle'].some(name => existsSync(join(fixture, name)))) {
      return { error: `Set KAST_ADOPTION_FIXTURES to a directory holding the ${entry.repository} checkout` };
    }
    const selected = await readVariant(variant);
    const directory = await createParticipantDirectory();
    let staged;
    try {
      const surface = admitParticipantSurface({ prompt: entry.prompt, directory });
      if (surface.state !== 'ADMITTED') return { error: `PARTICIPANT_SURFACE_REJECTED ${JSON.stringify(surface)}` };
      await run('rsync', ['-a', '--exclude', '.git', '--exclude', 'build', '--exclude', '.gradle', `${fixture}/`, `${directory}/`]);
      staged = await stagePlugin(selected);
      const started = Date.now();
      const { events, settlement } = await runSession({ directory, plugin: staged.plugin, prompt: entry.prompt });
      const record = readAdoptionTrace(events, settlement);
      const reply = events.findLast(event => event.type === 'result')?.result;
      return {
        output: typeof reply === 'string' ? reply : `[${record.settlement}] ${record.moves.map(move => move.tool).join(' > ')}`,
        metadata: { ...record, caseId, variant, model, expectation: entry.expectation,
          repository: entry.repository, split: entry.split,
          textDecidable: entry.textDecidable, skillSha256: staged.skillSha256, elapsedMillis: Date.now() - started },
      };
    } finally {
      await rm(directory, { recursive: true, force: true });
      if (staged) await rm(staged.tools, { recursive: true, force: true });
    }
  }
}
