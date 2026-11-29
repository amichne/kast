import { spawnSync } from 'node:child_process';
import { readFileSync, realpathSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { createCorpusSource } from './corpus-source.mjs';
import { runtimeEnvironment } from './skill-sandbox.mjs';

export function editSource(workspace, revision, git, path, before, after) {
  const tracked = createCorpusSource({ workspace, revision, git });
  if (!/^core\/src\/(main|test)\/kotlin\/.+\.kt$/.test(path) || !tracked.hasFile(path)) throw Error('PATH_REJECTED');
  const file = join(workspace,path);
  if (realpathSync(file) !== file || !before || before === after) throw Error('EDIT_REJECTED');
  const original = readFileSync(file,'utf8');
  const offset = original.indexOf(before);
  if (offset < 0 || original.indexOf(before,offset+1) >= 0) throw Error('EDIT_TARGET_NOT_UNIQUE');
  const updated = original.slice(0,offset) + after + original.slice(offset+before.length);
  if (Buffer.byteLength(updated) > 512*1024) throw Error('EDIT_SIZE_LIMIT');
  writeFileSync(file,updated);
  return { path, changed: true };
}

export function build(workspace, test = false, selectedTasks) {
  const tasks = selectedTasks ?? (test ? [':ktfmt:compileKotlin','--rerun',':ktfmt:compileTestKotlin','--rerun',':ktfmt:test','--rerun'] : [':ktfmt:compileKotlin']);
  const started = performance.now();
  const run = spawnSync('./gradlew',['--offline','--console=plain','--max-workers=2',...tasks], {
    cwd: workspace, env: runtimeEnvironment(), encoding:'utf8', timeout: test ? 240_000 : 120_000,
    maxBuffer: 2*1024*1024, killSignal:'SIGKILL',
  });
  const log = (run.stdout ?? '') + (run.stderr ?? '');
  const millis = Math.round(performance.now()-started);
  if (!run.error && run.status === 0 && log.includes('BUILD SUCCESSFUL')) return { outcome:'PASSED', millis, log };
  if (run.status === 1 && /^e: file:\/\/[^\n]+\/core\/src\/[^\n]+\.kt:\d+:\d+ /m.test(log))
    return { outcome:'FAILED', failureStage:'compile', millis, log };
  if (run.status === 1 && /\d+ tests? completed, \d+ failed/.test(log))
    return { outcome:'FAILED', failureStage:'test', millis, log };
  return { outcome:'INFRASTRUCTURE_ERROR', millis, log, error: run.error?.code ?? run.signal ?? 'GRADLE_FAILED' };
}
