// Codex adoption provider. One call runs one real `codex exec --json` session
// in an isolated fixture and CODEX_HOME. The private marketplace carries the
// selected Kast variant; the installed marketplace is disabled in the copied
// config. Kast's MCP and shell entry points are decision-only stubs.
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync } from 'node:fs';
import { cp, mkdir, mkdtemp, readdir, readFile, realpath, rm, writeFile } from 'node:fs/promises';
import { homedir, tmpdir } from 'node:os';
import { join } from 'node:path';
import { adoptionCase } from './adoption-cases.mjs';
import { classifyCodexEvent, isKastMove, readAdoptionTrace } from './adoption-trace.mjs';
import { admitParticipantSurface, createParticipantDirectory } from './participant-surface.mjs';

const proxy = new URL('./adoption-mcp-proxy.mjs', import.meta.url).pathname;
const variantsRoot = new URL('./adoption-variants/', import.meta.url).pathname;
const installedPlugin = process.env.KAST_ADOPTION_PLUGIN ??
  join(homedir(), '.local/share/kast/installation/share/kast/agent-tools/compositions/mcp/plugins/kast');
const installedExecutable = process.env.KAST_ADOPTION_KAST_EXECUTABLE ?? join(homedir(), '.local/bin/kast');
const userCodexHome = process.env.KAST_ADOPTION_CODEX_HOME ?? join(homedir(), '.codex');
const model = process.env.KAST_ADOPTION_MODEL ?? 'gpt-6-luna';
const reasoningEffort = process.env.KAST_ADOPTION_REASONING_EFFORT ?? 'low';
const toolLimit = Number(process.env.KAST_ADOPTION_TOOL_LIMIT ?? 8);
const timeoutMillis = Number(process.env.KAST_ADOPTION_TIMEOUT_MS ?? 300000);
const debug = process.env.KAST_ADOPTION_DEBUG === '1';
const sha256 = text => createHash('sha256').update(text).digest('hex');

function shellQuote(value) {
  return `'${String(value).replaceAll("'", "'\\''")}'`;
}

function run(command, args, options = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { stdio: ['ignore', 'ignore', 'pipe'], ...options });
    let stderr = '';
    child.stderr?.on('data', chunk => { stderr += chunk; });
    child.on('error', reject);
    child.on('exit', code => (code === 0 ? resolve() : reject(Error(`${command} exited ${code}: ${stderr.slice(0, 500)}`))));
  });
}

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

async function writeExecutable(path, text) {
  await writeFile(path, text, { mode: 0o755 });
}

async function stagePlugin(variant, rootDir, stubDir) {
  const marketplace = join(rootDir, 'marketplace');
  const plugin = join(marketplace, 'plugins/kast');
  await cp(installedPlugin, plugin, { recursive: true });
  const skillPath = join(plugin, 'skills/kast/SKILL.md');
  let skill = variant.files['SKILL.md'] ?? await readFile(skillPath, 'utf8');
  if (variant.files['description.txt']) skill = withDescription(skill, variant.files['description.txt']);
  await writeFile(skillPath, skill);

  // Codex consumes the same SessionStart envelope as Claude Code. The
  // context variant is a static response, so its hook never invokes Kast.
  if (variant.files['session-context.txt']) {
    const reply = join(plugin, 'hooks/session-context.json');
    await writeFile(reply, JSON.stringify({
      hookSpecificOutput: { hookEventName: 'SessionStart', additionalContext: variant.files['session-context.txt'].trim() },
    }));
    await writeFile(join(plugin, 'hooks/hooks.json'), JSON.stringify({
      hooks: { SessionStart: [{ hooks: [{ type: 'command', command: `cat ${shellQuote(reply)}`, timeout: 10 }] }] },
    }));
  } else {
    // Keep the installed command for baseline, but force the session stub to
    // win over ~/.local/bin so it cannot start a real Host.
    const hooksPath = join(plugin, 'hooks/hooks.json');
    const hooks = JSON.parse(await readFile(hooksPath, 'utf8'));
    hooks.hooks.SessionStart[0].hooks[0].command =
      `PATH=${shellQuote(stubDir)}:"$PATH" exec kast --internal-entrypoint=query hook session-start --host agent`;
    await writeFile(hooksPath, JSON.stringify(hooks));
  }

  await writeFile(join(plugin, '.mcp.json'), JSON.stringify({
    mcpServers: { kast: { command: '/bin/bash', args: ['-c',
      `PATH=${shellQuote(stubDir)}:"$PATH" exec node ${shellQuote(proxy)} ${shellQuote(installedExecutable)} --internal-entrypoint=mcp`] } },
  }));
  await mkdir(join(marketplace, '.agents/plugins'), { recursive: true });
  await writeFile(join(marketplace, '.agents/plugins/marketplace.json'), JSON.stringify({
    name: 'kast-session',
    interface: { displayName: 'Kast' },
    plugins: [{ name: 'kast', source: { source: 'local', path: './plugins/kast' }, policy: { installation: 'AVAILABLE', authentication: 'ON_INSTALL' }, category: 'Coding' }],
  }));
  return { marketplace, plugin, skillSha256: sha256(skill), contextText: variant.files['session-context.txt']?.trim() ?? null };
}

async function stageHome(variant, rootDir, staged) {
  const codeHome = join(rootDir, 'codex-home');
  await mkdir(codeHome, { recursive: true });
  await cp(join(userCodexHome, 'auth.json'), join(rootDir, 'auth.json'));
  let config = await readFile(join(userCodexHome, 'config.toml'), 'utf8');
  config = config.replace(/(\[plugins\."kast@kast"\]\n)enabled = true/, '$1enabled = false');
  config += `\n[marketplaces.kast-session]\nsource_type = "local"\nsource = ${JSON.stringify(staged.marketplace)}\n\n[plugins."kast@kast-session"]\nenabled = true\n`;
  await writeFile(join(rootDir, 'config.toml'), config);
  // Keep CODEX_HOME as a direct directory whose only user files are the copied
  // auth and config. The provider uses this directory, not the staging root.
  await writeFile(join(codeHome, 'config.toml'), config);
  await cp(join(rootDir, 'auth.json'), join(codeHome, 'auth.json'));
  return codeHome;
}

async function stageStubs(rootDir) {
  const stubDir = join(rootDir, 'bin');
  const log = join(rootDir, 'kast-stub.log');
  await mkdir(stubDir, { recursive: true });
  await writeExecutable(join(stubDir, 'kast'), `#!/bin/sh\nprintf '%s\\n' "kast $*" >> ${shellQuote(log)}\nexit 97\n`);
  await writeExecutable(join(stubDir, 'kast-recipe'), `#!/bin/sh\nprintf '%s\\n' "kast-recipe $*" >> ${shellQuote(log)}\nexit 97\n`);
  return { stubDir, log };
}

async function containsText(root, needle) {
  if (!needle || !existsSync(root)) return false;
  for (const entry of await readdir(root, { withFileTypes: true })) {
    const path = join(root, entry.name);
    if (entry.isDirectory()) {
      if (await containsText(path, needle)) return true;
    } else if (entry.isFile()) {
      try { if ((await readFile(path, 'utf8')).includes(needle)) return true; } catch {}
    }
  }
  return false;
}

function killProcessGroup(child) {
  if (!child.pid) return;
  try { process.kill(-child.pid, 'SIGKILL'); } catch { child.kill('SIGKILL'); }
}

async function removeOwned(path) {
  await rm(path, { recursive: true, force: true, maxRetries: 12, retryDelay: 250 });
}

function runSession({ directory, codeHome, plugin, stubDir, prompt, contextText }) {
  return new Promise(resolve => {
    const args = ['exec', '--json', '--cd', directory, '--model', model,
      '-c', `model_reasoning_effort=${reasoningEffort}`, '--dangerously-bypass-hook-trust',
      '--dangerously-bypass-approvals-and-sandbox', prompt];
    const environment = { ...process.env, CODEX_HOME: codeHome, PATH: `${stubDir}:${process.env.PATH}` };
    delete environment.CLAUDECODE;
    const child = spawn(process.env.KAST_ADOPTION_CODEX ?? 'codex', args,
      { cwd: directory, env: environment, stdio: ['ignore', 'pipe', 'pipe'], detached: true });
    const events = [];
    let stderr = '';
    let settlement = null;
    let toolUses = 0;
    let completed = false;
    child.stderr.on('data', chunk => { stderr += chunk; });
    const stop = reason => {
      if (!settlement) { settlement = reason; killProcessGroup(child); }
    };
    const timer = setTimeout(() => stop('TIMED_OUT'), timeoutMillis);
    let buffer = '';
    child.stdout.on('data', chunk => {
      buffer += chunk;
      const lines = buffer.split('\n');
      buffer = lines.pop() ?? '';
      for (const line of lines) {
        let event;
        try { event = JSON.parse(line); } catch { continue; }
        events.push(event);
        if (event.type === 'turn.completed' || event.type === 'result' || event.type === 'task_complete') completed = true;
        const uses = classifyCodexEvent(event);
        for (const use of uses) {
          toolUses += 1;
          if (isKastMove(use.kind)) stop('KAST_MOVE');
          else if (toolUses >= toolLimit) stop('TOOL_LIMIT');
        }
      }
    });
    child.on('exit', () => {
      clearTimeout(timer);
      if (buffer.trim()) { try { events.push(JSON.parse(buffer)); } catch {} }
      resolve({ events, settlement: settlement ?? (completed ? 'ANSWERED' : 'PROCESS_FAILED'), contextText, stderr: stderr.slice(0, 1000) });
    });
    child.on('error', () => { clearTimeout(timer); resolve({ events, settlement: 'PROCESS_FAILED', contextText, stderr: stderr.slice(0, 1000) }); });
  });
}

export default class AdoptionCodexProvider {
  id() { return `kast-adoption-codex:${model}:${reasoningEffort}`; }

  async callApi(_prompt, { vars: { caseId, variant = 'baseline' } }) {
    const entry = adoptionCase(caseId);
    const root = process.env.KAST_ADOPTION_FIXTURES;
    const fixture = root && join(root, entry.repository);
    if (!fixture || !['settings.gradle.kts', 'settings.gradle'].some(name => existsSync(join(fixture, name)))) {
      return { error: `Set KAST_ADOPTION_FIXTURES to a directory holding the ${entry.repository} checkout` };
    }
    const selected = await readVariant(variant);
    const directory = await createParticipantDirectory();
    const staging = await realpath(await mkdtemp(join(tmpdir(), 'kast-codex-adoption-')));
    let staged;
    try {
      const surface = admitParticipantSurface({ prompt: entry.prompt, directory });
      if (surface.state !== 'ADMITTED') return { error: `PARTICIPANT_SURFACE_REJECTED ${JSON.stringify(surface)}` };
      await run('rsync', ['-a', '--exclude', '.git', '--exclude', 'build', '--exclude', '.gradle', `${fixture}/`, `${directory}/`]);
      const stubs = await stageStubs(staging);
      staged = await stagePlugin(selected, staging, stubs.stubDir);
      const codeHome = await stageHome(selected, staging, staged);
      await run(process.env.KAST_ADOPTION_CODEX ?? 'codex', ['plugin', 'add', 'kast@kast-session', '--json'], {
        env: { ...process.env, CODEX_HOME: codeHome },
      });
      const pluginAvailable = true;
      const started = Date.now();
      const runResult = await runSession({ directory, codeHome, plugin: staged.plugin, stubDir: stubs.stubDir, prompt: entry.prompt, contextText: staged.contextText });
      const hookContextPersisted = await containsText(join(codeHome, 'sessions'), staged.contextText);
      const record = readAdoptionTrace(runResult.events, runResult.settlement, { expectedContext: staged.contextText, hookContextPersisted, pluginAvailable });
      const stubCalls = existsSync(stubs.log) ? await readFile(stubs.log, 'utf8') : '';
      return {
        output: `[${record.settlement}] ${record.moves.map(move => move.tool).join(' > ')}`,
        metadata: { ...record, caseId, variant, model, reasoningEffort, expectation: entry.expectation,
          repository: entry.repository, split: entry.split, textDecidable: entry.textDecidable,
          skillSha256: staged.skillSha256, elapsedMillis: Date.now() - started,
          stubCalls: stubCalls.split('\n').filter(Boolean).map(line => line.startsWith('kast ') ? 'kast' : 'kast-recipe'),
          semanticStubAttempt: stubCalls.split('\n').some(line => /kast(-recipe)? (query|call-sites|verdict|diagnostic|impact|dispatch-sites)/.test(line)),
          pluginAvailable,
          ...(debug ? { codexEventTypes: runResult.events.map(event => String(event?.type ?? '')).filter(Boolean),
          codexItemTypes: runResult.events.map(event => String(event?.item?.type ?? '')).filter(Boolean),
          codexItemSummaries: runResult.events.map(event => event?.item).filter(item => item && typeof item === 'object').map(item => ({
            type: item.type, keys: Object.keys(item).sort(), command: typeof item.command === 'string' ? item.command.slice(0, 160) : undefined,
            error: typeof item.message === 'string' ? item.message.slice(0, 240) : undefined,
          })), processStderr: runResult.stderr } : {}),
          hookContextPersisted,
          stagingRoot: process.env.KAST_ADOPTION_KEEP_STAGING === '1' ? staging : null,
          participantSurfaceSha256: surface.surfaceSha256 },
      };
    } finally {
      await removeOwned(directory);
      if (process.env.KAST_ADOPTION_KEEP_STAGING !== '1') await removeOwned(staging);
    }
  }
}
