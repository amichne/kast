import { readFileSync,writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';
import { createHash } from 'node:crypto';
import { funnelReport } from './corpus-funnel.mjs';

export function changeRow(attempt) {
  const counts=attempt.toolCounts;
  const passed=attempt.grade?.pass === true && !attempt.error;
  return {caseId:attempt.caseId,model:attempt.model,arm:attempt.arm,ordinal:attempt.ordinal,
    strict:passed,lenient:passed,error:Boolean(attempt.error),termination:attempt.termination ?? null,
    kastCalls:counts ? counts.kast ?? 0 : null,recipeCalls:counts ? counts.kast_recipe ?? 0 : null,
    completeKastCalls:attempt.completeKastCalls ?? null,compileCalls:counts?.compile_project ?? null,
    totalTokens:attempt.tokenUsage?.total ?? null,elapsedMillis:attempt.elapsedMillis ?? null,cost:attempt.cost ?? null,
    stage:attempt.error?.stage ?? null,reason:attempt.error?.reason ?? attempt.grade?.reason ?? null,
    diagnostics:attempt.diagnostics?.length ?? null,verifiedWithoutCompile:passed && attempt.checkedWithoutCompile === true};
}

export function sourceAdmissions(rows) {
  const cases = new Map();
  for (const row of rows.filter(r=>r.arm === 'source' && !r.error && r.termination === 'COMPLETED')) {
    const failures=cases.get(row.caseId) ?? new Set();
    if (!row.lenient) failures.add(row.model);
    cases.set(row.caseId,failures);
  }
  return Object.fromEntries([...cases].map(([id,models])=>[id,{failures:[...models].sort(),admitted:models.size>=2}]));
}

export function summarize(rows) {
  const result={};
  for (const model of new Set(rows.map(r=>r.model))) {
    result[model]={};
    for (const arm of new Set(rows.map(r=>r.arm))) {
      const selected=rows.filter(r=>r.model===model && r.arm===arm);
      const sum=k=>selected.some(r=>r[k] == null) ? null : selected.reduce((acc,r)=>acc+r[k],0);
      result[model][arm]={attempts:selected.length,infra:selected.filter(r=>r.error).length,
        oracle:selected.filter(r=>r.lenient).length,grounded:selected.filter(r=>r.lenient && (r.arm==='source' || r.completeKastCalls>0)).length,
        participantMillis:sum('elapsedMillis'),totalTokens:sum('totalTokens'),compiles:sum('compileCalls'),
        diagnosticCalls:sum('diagnostics'),verifiedWithoutCompile:selected.filter(r=>r.verifiedWithoutCompile).length};
    }
  }
  return result;
}

if (process.argv[1]===fileURLToPath(import.meta.url)) {
  const [out,...files]=process.argv.slice(2);
  const sources=files.map(file=>{
    const bytes=readFileSync(file);
    return {file,sha256:createHash('sha256').update(bytes).digest('hex'),row:changeRow(JSON.parse(bytes))};
  });
  const rows=sources.map(s=>s.row);
  const report=funnelReport(rows);
  writeFileSync(join(out,'ledger.json'),JSON.stringify({schemaVersion:1,sources:sources.map(({file,sha256})=>({file,sha256})),trials:rows},null,2)+'\n');
  writeFileSync(join(out,'report.json'),JSON.stringify({perModel:report.perModel,totals:summarize(rows),admission:sourceAdmissions(rows)},null,2)+'\n');
}
