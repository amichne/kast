// Compare JVM identities and individual invokes. Each position counts E9-mapped
// invocations within its enclosing JVM method. A source line alone collapses overloads.
const key = JSON.stringify;
const fail = reason => ({ pass: false, reason });

export function mappedLines(line, hunks = []) {
  let delta = 0;
  for (const [oldStart, oldCount, nextStart, nextCount] of hunks) {
    if (oldCount === 0) {
      if (line <= oldStart) break;
    } else {
      if (line < oldStart) break;
      if (line < oldStart + oldCount) {
        if (oldCount === nextCount) return [nextStart + line - oldStart, nextStart + line - oldStart];
        return [nextStart, nextStart + nextCount - 1];
      }
    }
    delta += nextCount - oldCount;
  }
  return [line + delta, line + delta];
}

export function gradeChange(task, before, after, hunks) {
  const renames = new Map(task.targets.map(id => [key(id), [id[0], task.to + id[1].slice(task.name.length), task.descriptor ?? id[2]]]));
  const renamed = id => renames.get(key(id)) ?? id;
  const methods = ids => ids.map(id => key(id)).sort();
  if (key(methods(before.methods.map(renamed))) !== key(methods(after.methods))) return fail('JVM_DECLARATIONS_DIFFER');
  const siteKey = (s, caller, target) => key([s.path, caller, s.pos, target]);
  const actual = new Map(after.sites.map(s => [siteKey(s,s.caller,s.target), s.line]));
  if (actual.size !== after.sites.length) throw Error('AMBIGUOUS_INVOKE_IDENTITY');
  if (after.sites.length !== before.sites.length) return fail('INVOKE_COUNT_DIFFERS');
  for (const s of before.sites) {
    const id = siteKey(s, renamed(s.caller), renamed(s.target));
    const observed = actual.get(id);
    if (observed === undefined) return fail('INVOKE_BINDING_DIFFERS');
    const [lo, hi] = mappedLines(s.line, hunks[s.path]);
    if (observed < lo || observed > hi) return fail('INVOKE_LOCATION_DIFFERS');
    actual.delete(id);
  }
  return { pass: true, reason: 'COMPILED_CALL_SITES_MATCH' };
}

export function targetReceipt(task, receipt) {
  if (!receipt?.preEdit || !receipt.complete || receipt.path !== task.file || receipt.first !== task.first || !task.mainSites.length) return false;
  const required = task.before ? task.before.sites.filter(s => task.targets.some(id => key(id) === key(s.target)))
    .map(s => s.path+':'+s.line) : task.mainSites;
  if (['TRACE','REFERENCES'].includes(receipt.proof)) {
    const {directory,sourceSets} = receipt.scope;
    if (receipt.proof === 'REFERENCES') {
      const counts = new Map();
      for (const site of new Set(required)) {
        const path=site.slice(0,site.lastIndexOf(':'));
        counts.set(path,(counts.get(path) ?? 0)+1);
      }
      if ([...counts].some(([path,n])=>(receipt.siteCounts?.[path] ?? 0)<n)) return false;
    }
    return required.every(site => {
      const path = site.slice(0,site.lastIndexOf(':'));
      return (directory === '.' || path === directory || path.startsWith(directory+'/')) &&
        sourceSets.includes(path.startsWith('core/src/test/') ? 'test' : 'main');
    });
  }
  if (!Array.isArray(receipt.sites)) return false;
  const sites = new Set(receipt.sites);
  return required.every(s => sites.has(s));
}

export function parseHunks(diff) {
  const files = {};
  let path;
  for (const line of diff.split('\n')) {
    if (line.startsWith('+++ b/')) {
      path = line.slice(6);
      files[path] = [];
    } else {
      const h = /^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@/.exec(line);
      if (h) files[path].push([+h[1], +(h[2] ?? 1), +h[3], +(h[4] ?? 1)]);
    }
  }
  return files;
}
