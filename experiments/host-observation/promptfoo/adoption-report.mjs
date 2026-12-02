#!/usr/bin/env node
// Summarize adoption outputs: per variant and expectation, the share of sessions
// that made a Kast move, the share whose first decisive move was Kast, and cost.
// Usage: node adoption-report.mjs OUTPUT.json [OUTPUT.json ...]
import { readFileSync } from 'node:fs';

export function adoptionRows(output) {
  return (output.results?.results ?? []).map(row => {
    const metadata = row.response?.metadata ?? {};
    return {
      caseId: row.vars?.caseId, variant: row.vars?.variant ?? 'baseline', model: metadata.model ?? null,
      expectation: metadata.expectation ?? null, textDecidable: metadata.textDecidable ?? null,
      settlement: metadata.settlement ?? 'PROVIDER_ERROR', kastMove: metadata.kastMove ?? null,
      firstDecisive: metadata.firstDecisive ?? null, costUsd: metadata.costUsd ?? null,
    };
  });
}

const share = (part, whole) => (whole ? `${part}/${whole}` : '-');

export function summarize(rows) {
  const groups = new Map();
  for (const row of rows) {
    const key = `${row.model ?? '?'} | ${row.variant} | ${row.expectation ?? '?'}`;
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(row);
  }
  const lines = ['| Model | Variant | Expectation | Settled | Kast move | Kast first | Mean cost |', '|---|---|---|---:|---:|---:|---:|'];
  for (const [key, group] of [...groups].sort(([a], [b]) => a.localeCompare(b))) {
    const settled = group.filter(row => !['PROVIDER_ERROR', 'PROCESS_FAILED', 'TIMED_OUT'].includes(row.settlement));
    const costs = settled.map(row => row.costUsd).filter(cost => typeof cost === 'number');
    lines.push(`| ${key.split(' | ').join(' | ')} | ${share(settled.length, group.length)} | ` +
      `${share(settled.filter(row => row.kastMove).length, settled.length)} | ` +
      `${share(settled.filter(row => row.firstDecisive === 'KAST').length, settled.length)} | ` +
      `${costs.length ? `$${(costs.reduce((a, b) => a + b, 0) / costs.length).toFixed(3)}` : '-'} |`);
  }
  return lines.join('\n');
}

export function perCase(rows) {
  const variants = [...new Set(rows.map(row => row.variant))].sort();
  const cases = [...new Set(rows.map(row => row.caseId))];
  const lines = [`| Case | ${variants.join(' | ')} |`, `|---|${variants.map(() => '---:').join('|')}|`];
  for (const caseId of cases) {
    const cells = variants.map(variant => {
      const group = rows.filter(row => row.caseId === caseId && row.variant === variant);
      return share(group.filter(row => row.kastMove).length, group.length);
    });
    lines.push(`| ${caseId} | ${cells.join(' | ')} |`);
  }
  return lines.join('\n');
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const rows = process.argv.slice(2).flatMap(path => adoptionRows(JSON.parse(readFileSync(path, 'utf8'))));
  console.log(`${summarize(rows)}\n\nKast moves per case:\n\n${perCase(rows)}`);
}
