import type { ExtensionAPI } from '@earendil-works/pi-coding-agent';
import { Type } from 'typebox';
import { readFileSync, realpathSync } from 'node:fs';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';
import { registerCorpusTools } from './corpus-tool.ts';
import { build, editSource } from './change-build.mjs';
import { withinWorkspace } from './corpus-source.mjs';
import { parseFlags, runSkillKast, runtimeEnvironment } from './skill-sandbox.mjs';

function response(value: unknown, details: Record<string,unknown> = {}, isError = false) {
  return {content:[{type:'text' as const,text:typeof value === 'string' ? value : JSON.stringify(value)}],details,isError};
}

export default function (pi: ExtensionAPI) {
  const workspace = realpathSync(process.env.KAST_CORPUS_WORKSPACE!);
  const revision = process.env.KAST_CORPUS_REVISION!;
  const git = process.env.KAST_CORPUS_GIT!;
  const kast = process.env.KAST_CORPUS_KAST;
  const auditFinal = process.env.KAST_CHANGE_AUDIT_FINAL === '1';
  let edits = 0;
  function invoke(args: string[], input?: string) {
    return spawnSync(kast!,args,{cwd:workspace,env:runtimeEnvironment(),encoding:'utf8',timeout:90_000,
      maxBuffer:4*1024*1024,killSignal:'SIGKILL',input});
  }
  const safePath = (path: string) => path === '.' || withinWorkspace(path) && realpathSync(join(workspace,path)) === join(workspace,path);
  function sourceLine(loc: any) {
    if (!loc || !withinWorkspace(loc.file) || !safePath(loc.file) || !Number.isSafeInteger(loc.range?.startInclusive)) return null;
    return readFileSync(join(workspace,loc.file),'utf8').slice(0,loc.range.startInclusive).split('\n').length;
  }
  function observe(argv: string[], stdout: string, status: number, recipe: boolean) {
    if ((edits && !auditFinal) || status !== 0 || !kast) return {};
    let data;
    try { data = JSON.parse(stdout); } catch { return {}; }
    function anchored(details: Record<string,unknown>) {
      const index = argv.indexOf('--ref');
      let ref = index < 0 ? undefined : argv[index+1];
      if (!ref && recipe && ['call-sites','verdict'].includes(argv[0])) {
        const flags: string[] = [];
        for (const flag of ['--name','--file','--line','--offset']) {
          const i=argv.indexOf(flag);
          if (i>=0) flags.push(flag,argv[i+1]);
        }
        if (!flags.includes('--file')) return {};
        // C's call-sites selector issues a fresh exact ref internally. Resolve the
        // identical selector to capture the declaration anchor for the receipt.
        const lookup=spawnSync('/bin/sh',[process.env.KAST_CORPUS_RECIPE!,'verdict',...flags],{
          cwd:workspace,env:{...runtimeEnvironment(),KAST_RECIPE_KAST:kast},encoding:'utf8',timeout:75_000});
        if (lookup.status!==0) return {};
        const selected=JSON.parse(lookup.stdout);
        if (selected.items?.length!==1 || !selected.items[0].ref) return {};
        ref=selected.items[0].ref;
      }
      if (!ref) return {};
      // A trusted bookkeeping read binds the participant's opaque ref to the private Host
      // and declaration. Its output never enters the participant conversation.
      const loc = invoke(['source','read','--ref',ref,'--json','--jq',
        '{root:.document.live.root,file:.document.snapshot.file,first:.document.text.lines.startInclusive,kind:.document.region.kind}']);
      if (loc.status !== 0) return {};
      const anchor = JSON.parse(loc.stdout);
      if (anchor.root !== workspace || anchor.kind !== 'declaration') return {};
      return {siteReceipts:[{path:anchor.file,first:anchor.first,preEdit:edits===0,edits,complete:true,...details}]};
    }
    function scopedProof() {
      const args = argv.slice(1).filter(a=>!['--retain','--relation-production-only','--relation-exclude-generated'].includes(a));
      const flags = parseFlags(args,new Set(['--ref','--file','--name','--line','--offset','--terminal','--relation','--output','--relation-in','--relation-source-set',
        '--fields','--max-results','--max-returned-bytes','--jq','--jq-max-bytes','--jq-timeout-ms']));
      if (!flags || (flags.get('--ref')?.length !== 1 && !(recipe && flags.get('--file')?.length===1)) || (flags.get('--relation-in')?.length ?? 0)>1) return {};
      const one = (key:string, value:string) => flags.get(key)?.length === 1 && flags.get(key)[0]===value;
      const trace=one('--terminal','trace') && !flags.has('--relation');
      const references=one('--relation','references') && one('--output','occurrences') && !flags.has('--terminal');
      if (!trace && !references) return {};
      const rows=recipe ? data.items : data.document?.items;
      if (!Array.isArray(rows) || !rows.length) return {};
      const siteCounts: Record<string,number> = {};
      if (references) {
        for (const row of rows) {
          const path=recipe ? row.file : row.occurrence?.occurrence?.file;
          const context=recipe ? row.context : row.occurrence?.context;
          if (withinWorkspace(path) && context==='CODE') siteCounts[path]=(siteCounts[path] ?? 0)+1;
        }
      }
      const sourceSets=(flags.get('--relation-source-set') ?? ['main','test']).filter((s:string)=>s==='main' || !argv.includes('--relation-production-only'));
      return anchored({proof:trace?'TRACE':'REFERENCES',...(references && {siteCounts}),
        scope:{directory:flags.get('--relation-in')?.[0] ?? '.',sourceSets}});
    }
    if (!recipe) {
      const doc = data.document;
      if (data.type !== 'complete' || doc?.live?.root !== workspace || doc?.coverage?.exhaustive !== true ||
          doc.status !== 'complete' || doc.original_evidence_summary?.failure_count !== 0 || doc.original_evidence_summary?.omission_count !== 0 ||
          doc.evidence_window?.type !== 'FINAL' || doc.next_cursor != null || doc.deferred_evidence?.length) return {};
      const groups = new Map<string,any>();
      for (const row of doc.items ?? []) {
        const occ = row.occurrence;
        if (!occ?.target || occ.context !== 'CODE') continue;
        const first = sourceLine(occ.target), line = sourceLine(occ.occurrence);
        if (!first || !line) continue;
        const id = [occ.target.file,first].join(':');
        const group = groups.get(id) ?? {path:occ.target.file,first,preEdit:edits===0,edits,complete:true,sites:[]};
        group.sites.push(occ.occurrence.file+':'+line);
        groups.set(id,group);
      }
      return groups.size ? {siteReceipts:[...groups.values()]} : argv[0] === 'query' ? scopedProof() : {};
    }
    const verdict = data.verdict;
    if (verdict?.type !== 'complete' || verdict.status !== 'complete' ||
        verdict.exhaustive !== true || verdict.failures !== 0 || verdict.omissions !== 0 || verdict.evidence_complete !== true) return {};
    if (argv[0] === 'verdict') return scopedProof();
    return argv[0] === 'call-sites' && Array.isArray(data.sites)
      ? anchored({sites:data.sites.filter((s:any)=>s.context === 'CODE').map((s:any)=>s.file+':'+s.line)}) : {};
  }

  function diagnostic(argv: string[], stdin?: string) {
    const allowed = new Set(['--path','--max-diagnostics','--jq','--jq-timeout-ms','--jq-max-bytes']);
    const flags = parseFlags(argv.slice(2),allowed);
    const path = flags?.get('--path')?.[0];
    if (stdin || flags?.get('--path')?.length !== 1 || !path || !safePath(path) ||
        (flags?.get('--jq') ?? []).some((v:string)=>/\b(env|input|inputs|include|import|module)\b|\$ENV/i.test(v)))
      return response('Diagnostic arguments rejected.',{reason:'DIAGNOSTIC_ARGUMENTS_REJECTED'},true);
    const result = runSkillKast(argv.includes('--json') ? argv : [...argv,'--json'],undefined,invoke);
    let data;
    try { data = JSON.parse(result.details.stdout); } catch { data = {}; }
    const d = data.document;
    const coverage = d?.coverage;
    const diagnostics = d?.diagnostics;
    const complete = result.details.status === 0 && data.type === 'complete' && d?.status === 'complete' &&
      d.live?.root === workspace && coverage?.exhaustive === true && coverage.requestedPath === path &&
      coverage.filesDiscovered > 0 && coverage.filesDiscovered === coverage.filesAnalyzed && coverage.filesSkipped === 0 &&
      Array.isArray(diagnostics) && d.progress?.stop === 'finished' && d.progress.knownDiagnosticCount === diagnostics.length;
    return response(result.content[0].text,{diagnostic:{path,edits,complete,
      errors: Array.isArray(diagnostics) ? diagnostics.filter((x:any)=>x.severity === 'error').length : null}},result.details.status !== 0);
  }
  const extension = {registerTool(tool: any) {
    if (tool.name === 'kast') {
      const execute = tool.execute;
      tool.description += ' Use diagnostic check --path PATH to check saved changes.';
      tool.execute = (id:string,args:any,...rest:any[]) => {
        if (args.argv?.[0] === 'diagnostic' && args.argv[1] === 'check') {
          try { return diagnostic(args.argv,args.stdin); } catch { return response('Diagnostic unavailable.',{reason:'DIAGNOSTIC_UNAVAILABLE'},true); }
        }
        return execute(id,args,...rest);
      };
    }
    if (tool.name === 'kast' || tool.name === 'kast_recipe') {
      const execute = tool.execute;
      tool.execute = async (...args:any[]) => {
        const editsBefore = edits;
        const result = await execute(...args);
        return {...result,details:{...result.details,editsBefore}};
      };
    }
    pi.registerTool(tool);
  }};
  registerCorpusTools(extension as ExtensionAPI,true,observe);
  pi.registerTool({
    name:'replace_text',label:'Edit Kotlin file',description:'Replace one exact, unique text span in an existing ktfmt module Kotlin source or test file. Reads and searches reflect saved changes.',
    parameters:Type.Object({path:Type.String({maxLength:512}),before:Type.String({minLength:1,maxLength:32000}),
      after:Type.String({maxLength:32000})},{additionalProperties:false}),
    async execute(_id,{path,before,after}) {
      try {
        const changed = editSource(workspace,revision,git,path,before,after);
        return response(changed,{edit:++edits,path});
      } catch (error) { return response({error:error instanceof Error ? error.message : 'EDIT_FAILED'},{reason:'EDIT_REJECTED'},true); }
    },
  });
  pi.registerTool({
    name:'compile_project',label:'Compile ktfmt',description:'Run the ktfmt module production Kotlin compile on the current checkout and return compiler diagnostics.',
    parameters:Type.Object({},{additionalProperties:false}),
    async execute() {
      const check = build(workspace);
      const log = check.log.replaceAll(workspace+'/','');
      return response(check.outcome === 'PASSED' ? 'Module compiled.' : log.slice(-12000),{compile:check.outcome,millis:check.millis},check.outcome !== 'PASSED');
    },
  });
}
