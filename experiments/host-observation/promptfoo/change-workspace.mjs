import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { build } from './change-build.mjs';
import { probeIndent } from './change-indent-probe.mjs';
import { catalog, snapshot } from './change-freeze.mjs';
import { gradeChange, mappedLines, parseHunks } from './change-grader.mjs';

export function diffWorkspace(workspace) {
  return execFileSync('git',['--no-pager','-C',workspace,'diff','--no-ext-diff','--no-textconv','--no-renames','--unified=0',catalog.revision,'--'],{encoding:'utf8'});
}

export function gradeWorkspace(workspace,task,baselineTests,artifacts) {
  const diff = diffWorkspace(workspace);
  writeFileSync(join(artifacts,'change.patch'),diff);
  const checked = build(workspace,true);
  writeFileSync(join(artifacts,'grade-gradle.log'),checked.log);
  if (checked.outcome === 'INFRASTRUCTURE_ERROR') throw Error('GRADER_'+checked.error);
  if (checked.failureStage === 'compile') {
    const grade = {pass:false,reason:'MODULE_COMPILE_FAILED',buildMillis:checked.millis,
      checks:{compile:'failed',tests:'skipped',bytecode:'skipped'}};
    writeFileSync(join(artifacts,'oracle.json'),JSON.stringify(grade)+'\n');
    return grade;
  }
  const actual = snapshot(workspace,task.id);
  writeFileSync(join(artifacts,'oracle.json'),JSON.stringify(actual)+'\n');
  const originalTests = actual.tests.count === baselineTests.count && actual.tests.sha256 === baselineTests.sha256;
  const hunks = parseHunks(diff);
  const [lo,hi] = mappedLines(task.line,hunks[task.file]);
  const definition = readFileSync(join(workspace,task.file),'utf8').split('\n').slice(lo-1,hi).join('\n');
  const named = new RegExp('\\bfun\\s+(?:(?![{}=;]).)*?\\b'+task.to+'\\s*\\(','s').test(definition);
  let grade = named ? gradeChange(task,task.before,actual[task.id],hunks) : {pass:false,reason:'SOURCE_DECLARATION_DIFFERS'};
  const testsPassed = originalTests && !actual.tests.unsuccessful && checked.outcome === 'PASSED';
  const checks = {compile:'passed',tests:testsPassed?'passed':'failed',bytecode:grade.pass?'passed':'failed',bytecodeReason:grade.reason};
  if (!testsPassed) grade = {pass:false,reason:originalTests?'MODULE_TEST_FAILED':'TEST_SET_DIFFERS'};
  else if (grade.pass && task.id === 'paragraph-indent') grade = probeIndent(workspace,task,artifacts);
  return {...grade,checks,buildMillis:checked.millis,tests:actual.tests};
}
