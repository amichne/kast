import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

export const catalog = JSON.parse(readFileSync(new URL('./change-cases.json',import.meta.url)));
const snapshotScript = fileURLToPath(new URL('./change_snapshot.py',import.meta.url));
export function snapshot(workspace, id) {
  return JSON.parse(execFileSync('python3',[snapshotScript,workspace,...(id ? [id] : [])],{encoding:'utf8',timeout:90_000,maxBuffer:16*1024*1024}));
}

export function freeze(e9, baseline) {
  return catalog.cases.map(task => {
    const rows = e9.filter(r => r.name === task.name && r.file === task.file && r.first === task.first);
    if (rows.length !== 1) throw Error('E9_DECLARATION_MISSING');
    const {jvmMethods,callSites} = rows[0];
    const targets = jvmMethods.map(m => [m.owner,m.name,m.descriptor]);
    const names = new Set(targets.map(id => JSON.stringify(id)));
    const before = baseline[task.id];
    const mainSites = [...new Set(before.sites.filter(s => names.has(JSON.stringify(s.target)) && s.path.startsWith('core/src/main/kotlin/'))
      .map(s => s.path+':'+s.line))].sort();
    if (!targets.length || !mainSites.length || JSON.stringify(mainSites) !== JSON.stringify([...callSites].sort()) ||
        !before.sites.some(s => !names.has(JSON.stringify(s.target))) || !targets.every(id=>before.methods.some(m=>JSON.stringify(m)===JSON.stringify(id))) ||
        before.methods.some(m => m[1] === task.to && (!task.descriptor || m[2] === task.descriptor))) throw Error('UNQUALIFIED_ORACLE_'+task.id);
    const prompt = task.request?.replace('{file}',task.file) ??
      `Rename ${task.signature} at ${task.file}:${task.line} to ${task.to}. Update every caller and keep the module compiling.`;
    return {...task,targets,mainSites,before,prompt};
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [workspace, e9] = process.argv.slice(2);
  if (execFileSync('git',['-C',workspace,'rev-parse','HEAD'],{encoding:'utf8'}).trim() !== catalog.revision ||
      execFileSync('git',['-C',workspace,'status','--porcelain','--untracked-files=no'],{encoding:'utf8'}).trim()) throw Error('BASELINE_REVISION_MISMATCH');
  const baseline = snapshot(workspace);
  if (baseline.tests.unsuccessful) throw Error('BASELINE_TESTS_FAILED');
  console.log(JSON.stringify({revision:catalog.revision,tests:baseline.tests,cases:freeze(JSON.parse(readFileSync(e9)),baseline)},null,2));
}
