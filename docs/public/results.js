// Shows the latest experiment results. Each page holds the last known value, and this script replaces
// it with the one in the results file. If the file or a key is missing, the page keeps what it has.
// `docs/internal/results.py` checks the same markers before a change lands.
(() => {
  const source = 'https://raw.githubusercontent.com/amichne/kast/main/docs/results.json';
  const comparisons = { '=': (a, b) => a === b, '<': (a, b) => a < b, '>': (a, b) => a > b };
  let results;

  async function read() {
    const response = await fetch(source, { signal: AbortSignal.timeout(5000) });
    if (!response.ok) throw new Error(`Kast results: HTTP ${response.status}`);
    const document = await response.json();
    if (document.format !== 1) throw new Error(`Kast results: format ${document.format}`);
    return document.runs;
  }

  // `uses.exact` is a figure of the run `uses`. `uses.kast` is a fact about that run, such as its version.
  function lookup(runs, key) {
    const [run, name] = key.split('.');
    return runs[run]?.figures[name]?.value ?? runs[run]?.[name];
  }

  function show(runs) {
    for (const element of document.querySelectorAll('[data-result]')) {
      const value = lookup(runs, element.dataset.result);
      const text = typeof value === 'number' ? value.toLocaleString('en-US') : value;
      // Change the text node itself, because React keeps a reference to it.
      if (typeof text === 'string' && element.firstChild) element.firstChild.data = text;
    }
    // A sentence such as "none was wrong" goes away when the figures stop supporting it.
    for (const element of document.querySelectorAll('[data-result-claim]')) {
      const [left, comparison, right] = element.dataset.resultClaim.split(' ');
      const [a, b] = [left, right].map(term => /^\d+$/.test(term) ? Number(term) : lookup(runs, term));
      if (a !== undefined && b !== undefined) element.hidden = !comparisons[comparison](a, b);
    }
  }

  async function update() {
    if (!document.querySelector('[data-result], [data-result-claim]')) return;
    try {
      results ??= read();
      show(await results);
    } catch (error) {
      results = undefined;
      console.warn(error);
    }
  }

  window.addEventListener('mintlify:navigate', update);
  update();
})();
