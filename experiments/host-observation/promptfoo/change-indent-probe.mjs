import { execFileSync } from 'node:child_process';
import { copyFileSync, constants, readFileSync, unlinkSync,writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { build } from './change-build.mjs';

export function zeroIndentCalls(disassembly,descriptor) {
  let previous = null, count = 0;
  for (const line of disassembly.split('\n')) {
    const op = /^\s*\d+:\s+([a-z][a-z0-9_]*)(.*)$/.exec(line);
    if (!op) { previous=null; continue; }
    const target = op[2].split('// Method ')[1];
    if (op[1].startsWith('invoke') && target === 'newParagraph:'+descriptor) {
      if (previous !== 'iconst_0') return -1;
      count++;
    }
    previous=op[1];
  }
  return count;
}

export function probeIndent(workspace,task,artifacts) {
  const owner=task.targets[0][0];
  const disassembly=execFileSync('javap',['-c','-p',join(workspace,'core/build/classes/kotlin/main',owner+'.class')],{encoding:'utf8',timeout:30_000});
  const zeroCalls=zeroIndentCalls(disassembly,task.descriptor);
  if (zeroCalls !== task.mainSites.length) return {pass:false,reason:'EXISTING_CALL_ARGUMENT_DIFFERS',zeroCalls};
  const name='org.jetbrains.kotlinx.ktfmt.kdoc.ParagraphIndentCheck';
  const file=join(workspace,'core/src/test/kotlin',name.replaceAll('.','/')+'.kt');
  copyFileSync(new URL('./change-probes/ParagraphIndentCheck.kt',import.meta.url),file,constants.COPYFILE_EXCL);
  try {
    const check=build(workspace,false,[':ktfmt:test','--tests',name,'--rerun']);
    writeFileSync(join(artifacts,'grade-probe.log'),check.log);
    if (check.outcome==='INFRASTRUCTURE_ERROR') throw Error('INDENT_PROBE_UNAVAILABLE');
    if (check.outcome==='FAILED') return {pass:false,reason:'NONZERO_INDENT_PROBE_FAILED',zeroCalls};
    const xml=readFileSync(join(workspace,'core/build/test-results/test','TEST-'+name+'.xml'),'utf8');
    if (!xml.includes('tests="1"') || !xml.includes('failures="0"') || !xml.includes('errors="0"') || !xml.includes('skipped="0"') ||
        !xml.includes('storesTheRequestedInitialIndent')) throw Error('INDENT_PROBE_UNOBSERVED');
    writeFileSync(join(artifacts,'grade-probe.xml'),xml);
    return {pass:true,reason:'COMPILED_CALL_SITES_MATCH',zeroCalls,nonzeroProbe:'PASSED'};
  } finally { unlinkSync(file); }
}
