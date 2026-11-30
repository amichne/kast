import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { basename, dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { build } from './change-build.mjs';
import { catalog } from './change-freeze.mjs';
import { parseHunks, targetReceipt } from './change-grader.mjs';
import { finalSiteComparison } from './change-final-sites.mjs';
import { gradeWorkspace, diffWorkspace } from './change-workspace.mjs';
import { delegatePiModel } from './corpus-cases.mjs';
import { developerSystem } from './developer-provider.mjs';
import { createParticipantDirectory } from './participant-surface.mjs';
import { projectPiTrial } from './pi-accounting.mjs';
import { binary, runIsolatedPi } from './skill-provider.mjs';

const extension = fileURLToPath(new URL('./change-tool.ts',import.meta.url));
const baseTools = ['list_files','read_file','search_source','replace_text','compile_project'];
const sha = value => createHash('sha256').update(value).digest('hex');
const git = (ws,...args) => execFileSync('git',['-C',ws,...args],{encoding:'utf8',timeout:90_000}).trim();
const models = ['gpt-6-luna','gpt-6.2-sol','claude-sonnet-5-5'];

function summarize(trial,task,tools) {
  const projection = projectPiTrial(trial);
  const calls = trial.calls ?? [];
  const toolCounts = Object.fromEntries(tools.map(t=>[t,calls.filter(c=>c.tool === t).length]));
  const edits = calls.filter(c=>Number.isSafeInteger(c.edit));
  const last = Math.max(0,...edits.map(c=>c.edit));
  const checks = calls.flatMap(c=>c.diagnostic ? [c.diagnostic] : []);
  const clean = checks.filter(d=>d.edits === last && d.complete && d.errors === 0);
  const complete = calls.flatMap(c=>c.siteReceipts ?? []).filter(r=>targetReceipt(task,r));
  const semanticCalls = calls.filter(c=>['kast','kast_recipe'].includes(c.tool)).map(c=>{
    const args = Array.isArray(c.argv) ? c.argv : [];
    const known = ['query','diagnostic','describe','result','source','verdict','call-sites','impact'];
    return {tool:c.tool,editsBefore:c.editsBefore,command:known.includes(args[0]) ? args[0] : 'other',
      references:args.includes('references'),trace:args.includes('trace'),
      complete:c.receipt?.complete === true,hostRejected:c.receipt?.hostRejected === true,
      reason:c.reason ?? c.receipt?.failureKind ?? null,matchedTarget:(c.siteReceipts ?? []).some(r=>targetReceipt(task,r))};
  });
  const checked = edits.length>0 && edits.every(c=>clean.some(d=>d.path === '.' || c.path === d.path || c.path.startsWith(d.path+'/')));
  return {
    elapsedMillis:Math.round(trial.elapsedMillis ?? 0),tokenUsage:projection.tokenUsage ?? null,
    knownTokens:trial.finalizedUsage?.total ?? trial.usage?.total ?? null,cost:projection.cost ?? null,
    providerResponses:trial.providerResponses ?? null,toolCounts,edits:last,
    toolFailures:calls.filter(c=>c.reason || c.compile === 'INFRASTRUCTURE_ERROR').map(c=>({tool:c.tool,reason:c.reason ?? c.compile})),
    targetReceipts:complete,completeKastCalls:complete.length,diagnostics:checks,
    ...(process.env.KAST_CHANGE_AUDIT_FINAL === '1' && {postEditReceipts:calls.flatMap(c=>c.siteReceipts ?? []).filter(r=>r.preEdit===false)}),
    semanticCalls,traceCalls:calls.filter(c=>c.argv?.includes('trace')).length,
    checkedFinalEdits:checked,checkedWithoutCompile:checked && toolCounts.compile_project === 0,
    surface:trial.participantSurface?.state ?? null,systemSha256:trial.systemSha256 ?? null,
    termination:trial.termination ?? (trial.error ? 'PROVIDER_ERROR' : 'COMPLETED'),
    terminalCause:trial.terminalCause ?? null,
  };
}

export async function runChange({frozen, id, model, arm, ordinal, corpus, pool, warm, out}) {
  const task = frozen.cases.find(t=>t.id === id);
  if (frozen.revision !== catalog.revision || !task || !models.includes(model) || !['source','kast'].includes(arm) ||
      !Number.isSafeInteger(ordinal) || ordinal < 1) throw Error('TASK_IDENTITY_REJECTED');
  const evidence = {caseId:id,model,arm,ordinal,revision:frozen.revision,promptSha256:sha(task.prompt),effort:'low'};
  mkdirSync(out); // A retry must use a new output path.
  const root = realpathSync(corpus), parent = realpathSync(pool);
  let stage = 'PREPARATION', directory, workspace, lock, cleanBefore = false, settled = true;
  try {
    directory = await createParticipantDirectory(parent);
    if (arm === 'source') {
      workspace = join(directory,'ktfmt');
      execFileSync('git',['-c','advice.detachedHead=false','clone','-q','--no-local',root,workspace]);
    } else {
      workspace = realpathSync(warm);
      if (dirname(workspace) !== parent || basename(workspace) !== 'ktfmt' || workspace === root || git(workspace,'rev-parse','--show-toplevel') !== workspace)
        throw Error('PRIVATE_WORKSPACE_REQUIRED');
      const lease=join(parent,'ktfmt.lock');
      mkdirSync(lease);
      lock=lease;
    }
    if (git(workspace,'rev-parse','HEAD') !== frozen.revision || git(workspace,'status','--porcelain','--untracked-files=normal')) throw Error('DIRTY_OR_WRONG_REVISION');
    cleanBefore=true;
    const pre = build(workspace);
    writeFileSync(join(out,'prepare-gradle.log'),pre.log);
    if (pre.outcome !== 'PASSED') throw Error('BASELINE_COMPILE_FAILED');
    evidence.precompileMillis=pre.millis;
    let kast='',skill;
    if (arm==='kast') {
      stage='HOST_PREFLIGHT';
      kast=await binary(process.env.KAST_EVAL_KAST,'kast');
      const started=performance.now();
      const q=JSON.parse(execFileSync(kast,['query','--name','formatLambdaExpression','--kind','function','--fields','name,location','--json'],{cwd:workspace,encoding:'utf8',timeout:300_000}));
      const d=q.document;
      if (q.type!=='complete' || d.live.root!==workspace || d.status!=='complete' || !d.coverage.exhaustive ||
          d.original_evidence_summary.failure_count || d.original_evidence_summary.omission_count || !d.items?.length) throw Error('PRIVATE_HOST_UNAVAILABLE');
      evidence.hostPreflightMillis=Math.round(performance.now()-started);
      skill=readFileSync(process.env.KAST_CORPUS_SKILL,'utf8');
      evidence.skillSha256=sha(skill);
    }
    stage='PARTICIPANT';
    const tools=arm==='kast' ? [...baseTools,'kast','kast_recipe'] : [...baseTools];
    const deadline=process.env.KAST_CHANGE_SPEND_DEADLINE;
    const timeout=deadline ? Math.min(480_000,Date.parse(deadline)-Date.now()) : 480_000;
    if (!Number.isFinite(timeout) || timeout<1_000) throw Error('MODEL_SPEND_CUTOFF');
    const trial=await runIsolatedPi({directory,prompt:task.prompt,system:developerSystem,model:delegatePiModel(model),
      inlineSkill:skill,effort:'low',toolNames:tools,extension,timeout,captureLimits:true,visiblePaths:[workspace],
      toolUsagePolicy:'no-model-helpers',extensionEnvironment:{
        KAST_CORPUS_WORKSPACE:workspace,KAST_CORPUS_GIT:await binary(undefined,'git'),KAST_CORPUS_REVISION:frozen.revision,KAST_CORPUS_KAST:kast,
        ...(kast && {KAST_CORPUS_RECIPE:realpathSync(process.env.KAST_EVAL_RECIPE)}),
        ...(process.env.KAST_CHANGE_AUDIT_FINAL==='1' && {KAST_CHANGE_AUDIT_FINAL:'1'}),
      }});
    Object.assign(evidence,summarize(trial,task,tools));
    if (trial.error || trial.termination) throw Error(trial.termination ?? 'PARTICIPANT_RUNTIME_FAILED');
    if (evidence.toolFailures.some(f=>['INFRASTRUCTURE_ERROR','KAST_EFFECT_UNAVAILABLE','DIAGNOSTIC_UNAVAILABLE'].includes(f.reason))) throw Error('PARTICIPANT_TOOL_UNAVAILABLE');
    stage='GRADING';
    if (evidence.postEditReceipts) evidence.finalSites=finalSiteComparison(task,evidence.postEditReceipts,evidence.edits,parseHunks(diffWorkspace(workspace)));
    evidence.grade=gradeWorkspace(workspace,task,frozen.tests,out);
  } catch (err) {
    if (err.trial) Object.assign(evidence,summarize(err.trial,task,arm==='kast' ? [...baseTools,'kast','kast_recipe'] : baseTools));
    settled=err.code!=='PI_CHILD_REAP_UNAVAILABLE';
    evidence.error={stage,reason:err.code ?? (String(err.message).startsWith('Pi credential rejected:') ? 'PI_CREDENTIAL_REJECTED' :
      /^[A-Z0-9_]+$/.test(err.message) ? err.message : 'EXECUTION_FAILED')};
    if (workspace && cleanBefore && settled) writeFileSync(join(out,'change.patch'),diffWorkspace(workspace));
  } finally {
    if (settled) {
      if (lock && cleanBefore) {
        git(workspace,'restore','--source',frozen.revision,'--','core/src/main/kotlin','core/src/test/kotlin');
        if (git(workspace,'status','--porcelain')) evidence.error={stage:'CLEANUP',reason:'PRIVATE_RESET_FAILED'};
      }
      if (lock) rmSync(lock,{recursive:true});
      if (directory) rmSync(directory,{recursive:true,force:true});
    }
    writeFileSync(join(out,'result.json'),JSON.stringify(evidence,null,2)+'\n');
  }
  return evidence;
}
if (process.argv[1]===fileURLToPath(import.meta.url)) {
  const [file,id,model,arm,ordinal,corpus,pool,warm,out]=process.argv.slice(2);
  const result=await runChange({frozen:JSON.parse(readFileSync(file)),id,model,arm,ordinal:Number(ordinal),
    corpus,pool,warm,out:resolve(out)});
  console.log(JSON.stringify({id,model,arm,ordinal,pass:result.grade?.pass ?? null,error:result.error ?? null}));
}
