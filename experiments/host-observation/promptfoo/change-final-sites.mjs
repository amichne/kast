import { mappedLines } from './change-grader.mjs';

// Match the narrowest ending interval first so a broad changed hunk cannot
// consume a site needed for a narrower line. Consume every occurrence once.
export function compareSites(expected, actual) {
  const unmatched = [...actual].sort((a,b)=>a.line-b.line);
  const missing = [];
  for (const site of [...expected].sort((a,b)=>a.end-b.end || b.start-a.start)) {
    const i = unmatched.findIndex(s=>s.file===site.file && s.line>=site.start && s.line<=site.end);
    if (i<0) missing.push(site);
    else unmatched.splice(i,1);
  }
  return {missing,extra:unmatched,match:!missing.length && !unmatched.length};
}

export function finalSiteComparison(task, receipts, edits, hunks) {
  const [start,end] = mappedLines(task.first,hunks[task.file]);
  const final = receipts.filter(r=>edits>0 && r.edits===edits && r.complete && r.preEdit===false && r.path===task.file &&
    r.first>=start && r.first<=end && Array.isArray(r.sites));
  const expected = task.before.sites.filter(s=>task.targets.some(t=>t.every((v,i)=>v===s.target[i]))).map(s=>{
    const [start,end]=mappedLines(s.line,hunks[s.path]);
    return {file:s.path,start,end};
  });
  const comparisons = final.map(r=>{
    const actual = r.sites.map(site=>{
      const colon=site.lastIndexOf(':');
      return {file:site.slice(0,colon),line:Number(site.slice(colon+1))};
    });
    return compareSites(expected,actual);
  });
  return {assessed:comparisons.length>0,match:comparisons.some(c=>c.match),comparisons};
}
