// ---------- Data ----------
const GZ = "/*DATA*/";
const bytes = Uint8Array.from(atob(GZ), (c) => c.charCodeAt(0));
const DATA = await new Response(new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'))).json();
const layers = DATA.layers;
const NET = DATA.network;
const $ = (id) => document.getElementById(id);
const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);
const byLayer = Object.fromEntries(layers.map((l) => [l.id, l]));
const split = (k) => { const i = k.indexOf('|'); return [k.slice(0, i), k.slice(i + 1)]; };

// Module and lane nodes arrive as compact facts; spell out their labels and sentences here.
const modFacts = {};
for (const n of byLayer.modules.nodes) {
  modFacts[n.id] = n;
  Object.assign(n, {
    label: n.id, sub: n.group === 'outside' ? '' : n.role.toLowerCase().replaceAll('_', ' '), activity: n.c90 / n.top,
    summary: `${n.c90} commits in the last 90 days, ${n.c30} in the last 30.`,
    detail: `Lives in ${n.dir}. Capability ${n.cap}, role ${n.role}. ${n.mf ? `${n.mf} main Kotlin files. ` : ''}Commits are counted by each file's current location, so code that moved keeps its history.`,
  });
}
for (const n of byLayer.lanes.nodes) {
  const m = modFacts[n.id], L = byLayer.lanes, row = L.groups.find((g) => g.id === n.group).label;
  Object.assign(n, { label: n.id, sub: m.sub, modules: [n.id], files: [m.dir],
    summary: `The ${L.columns[n.col].toLowerCase()} of the ${row.toLowerCase()} lane.`, detail: m.detail });
}
for (const l of layers) {
  l.order = [];
  for (const g of l.groups) for (const n of l.nodes) if (n.group === g.id) l.order.push(n);
  l.byId = Object.fromEntries(l.nodes.map((n) => [n.id, n]));
}

// Every edge in one list: authored flow, lives-in and Gradle dependencies come from the layers, uses and same-file from mining.
const EDGES = NET.edges.slice();
for (const l of layers) {
  if (l.id === 'lanes') continue;
  for (const e of l.edges) EDGES.push({ a: `${l.id}|${e.from}`, b: `${l.id}|${e.to}`, t: l.id === 'modules' ? 'dep' : 'flow', label: e.label === 'depends on' ? '' : (e.label || '') });
  if (l.id !== 'modules') for (const n of l.nodes) for (const m of n.modules || []) EDGES.push({ a: `${l.id}|${n.id}`, b: `modules|${m}`, t: 'in', label: '' });
}
const ADJ = {};
for (const e of EDGES) { (ADJ[e.a] ||= []).push(e); (ADJ[e.b] ||= []).push(e); }
const nodeOf = (k) => { const [lid, id] = split(k); return byLayer[lid].byId[id]; };
// A lane is a module seen by role, so it shares the module's connections.
const canon = (lid, id) => (lid === 'lanes' ? `modules|${id}` : `${lid}|${id}`);

// ---------- Look ----------
const NL = layers.filter((l) => l.id !== 'lanes');
const LCOL = Object.fromEntries(NL.map((l, i) => [l.id, `var(--series-${i + 1})`]));
LCOL.lanes = LCOL.modules;
const AREAS = byLayer.modules.groups;
const ACOL = Object.fromEntries(AREAS.map((g, i) => [g.id, `var(--series-${(i % 10) + 1})`]));
const KINDS = [
  { t: 'uses', label: 'Uses, confirmed by Kast', dash: '4 3', verbs: ['uses', 'is used by'], titles: ['Uses, confirmed by Kast', 'Used by, confirmed by Kast'] },
  { t: 'flow', label: 'Authored flow', dash: '', verbs: ['leads to', 'comes from'], titles: ['Leads to', 'Comes from'] },
  { t: 'same', label: 'Same source file', dash: '1 3', verbs: ['shares a file with', 'shares a file with'], titles: ['Same source file', 'Same source file'] },
  { t: 'in', label: 'Lives in module', dash: '', verbs: ['lives in', 'holds'], titles: ['Lives in', 'Steps that live here'] },
  { t: 'dep', label: 'Gradle dependency', dash: '', verbs: ['depends on', 'is a dependency of'], titles: ['Depends on', 'Depended on by'] },
];
const KIND = Object.fromEntries(KINDS.map((k) => [k.t, k]));
const dot = (c, size = 7) => `<i style="background:${c};width:${size}px;height:${size}px"></i>`;
const lineSample = (dash, color = 'currentColor') => `<svg width="18" height="6"><line x1="1" y1="3" x2="17" y2="3" stroke="${color}" stroke-width="1.5"${dash ? ` stroke-dasharray="${dash}"` : ''}/></svg>`;
const svgEl = (tag, attrs) => { const e = document.createElementNS('http://www.w3.org/2000/svg', tag); for (const k in attrs) e.setAttribute(k, attrs[k]); return e; };
const trunc = (s, n) => (s.length > n ? s.slice(0, n - 1) + '…' : s);
const reduceMotion = matchMedia('(prefers-reduced-motion: reduce)').matches;

// Cross-layer reach of one key: Kast uses and shared files into each other layer, weighted by use count.
function reach(k) {
  const [lid] = split(k), out = {};
  for (const e of ADJ[k] || []) {
    if (e.t !== 'uses' && e.t !== 'same' && e.t !== 'in') continue;
    const other = e.a === k ? e.b : e.a, [ol] = split(other);
    if (ol === lid) continue;
    out[ol] = (out[ol] || 0) + (e.n || 1);
  }
  return out;
}
const sum = (o) => Object.values(o).reduce((a, b) => a + b, 0);
const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));

// ---------- Shared pieces ----------
const VIEW_IDS = ['connections', 'modules', ...layers.filter((l) => l.id !== 'modules').map((l) => l.id)];
const VIEW_LABEL = { connections: 'Connections' };
for (const l of layers) VIEW_LABEL[l.id] = l.label;
let view = 'connections';
const nets = {};
const colorOf = (k) => { const [lid, id] = split(k); return lid === 'modules' && view === 'modules' ? ACOL[modFacts[id].group] : LCOL[lid]; };
const layerIndex = (k) => NL.findIndex((l) => l.id === split(k)[0]);
const keyLink = (k, meta = '') => { const n = nodeOf(k); return `<button class="link" data-go="${esc(k)}">${dot(colorOf(k))}${esc(n.label)}${meta ? ` <span class="ui-muted">${esc(meta)}</span>` : ''}</button>`; };
// A ranked list with a bar per row in the color of the row's layer; the first 10 rows show, the rest open on request.
function relList(title, items, bars) {
  const max = Math.max(1, ...items.map((i) => i.w));
  let h = `<div><div class="ui-label">${title} <span class="ui-num">${items.length}</span></div><div class="rel">`;
  items.forEach((it, i) => {
    h += `<div class="rr" style="display:contents"${i >= 10 ? ' hidden' : ''}><div style="min-width:0">${it.html}</div>` +
      (bars ? `<span class="bar" style="width:${Math.max(2, (it.w / max) * 56).toFixed(1)}px;background:${it.color || 'var(--chart-1)'}"></span>` : '<span></span>') +
      `<span class="n">${it.count || ''}</span></div>`;
  });
  h += '</div>';
  if (items.length > 10) h += `<button class="link" data-more style="margin-top:4px">Show all ${items.length}</button>`;
  return h + '</div>';
}

// ---------- Force network (Connections and Modules) ----------
const PHYS = { uses: [70, 0.03], flow: [38, 0.08], same: [30, 0.05], in: [90, 0.02], dep: [70, 0.02] };
let netSeed = 7;
const rnd = () => { netSeed = (netSeed + 0x6D2B79F5) | 0; let t = Math.imul(netSeed ^ (netSeed >>> 15), 1 | netSeed); t ^= t + Math.imul(t ^ (t >>> 7), 61 | t); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
function ring(ids, W, H, k) {
  const out = {}, cx = W / 2, cy = H / 2;
  ids.forEach((id, i) => { const a = -Math.PI / 2 + (i * 2 * Math.PI) / ids.length; out[id] = { x: cx + W * k * Math.cos(a), y: cy + H * k * Math.sin(a), a }; });
  return out;
}

function makeNet(host, cfg) {
  const S = { sel: null, hover: null, depth: 1, path: null, pathMode: false, W: 0, H: 0, laid: false,
    kinds: Object.fromEntries(cfg.kinds.map((t) => [t, cfg.kindsOn.includes(t)])),
    shown: Object.fromEntries(cfg.groups.map((g) => [g.id, g.on !== false])) };
  host.innerHTML = `<div class="nctl"><div class="nsearch"><input type="search" placeholder="${esc(cfg.placeholder)}" aria-label="${esc(cfg.placeholder)}" autocomplete="off"><div class="nres" hidden></div></div>` +
    `<div class="ui-seg" aria-label="Neighborhood depth"><button data-value="1" aria-selected="true">1 hop</button><button data-value="2">2 hops</button></div>` +
    `<button class="ui-btn outline sm" data-act="path" disabled>Find path</button><button class="ui-btn outline sm" data-act="clear">Clear</button></div>` +
    `<div class="nchips" data-row="kinds" role="group" aria-label="Connection kinds"></div><div class="nchips" data-row="groups" role="group" aria-label="Groups shown"></div>` +
    `<div class="nstage"><svg class="netsvg" role="img"><g class="ge"></g><g class="gn"></g><g class="gl"></g></svg><div class="nhint ui-caption"></div></div>`;
  const q = (s) => host.querySelector(s);
  const svg = q('svg'), eg = q('.ge'), ng = q('.gn'), lg = q('.gl'), hint = q('.nhint'), pathBtn = q('[data-act=path]');
  const groupLabel = (g) => cfg.groups.find((x) => x.id === g).label;
  const NN = cfg.keys.map((k) => ({ k, g: cfg.groupOf(k), n: nodeOf(k), x: 0, y: 0, vx: 0, vy: 0, deg: 0, r: 4, fx: null, fy: null }));
  const NK = Object.fromEntries(NN.map((o) => [o.k, o]));
  const NE = EDGES.filter((e) => cfg.kinds.includes(e.t) && NK[e.a] && NK[e.b] && e.a !== e.b)
    .map((e) => ({ ...e, A: NK[e.a], B: NK[e.b], cross: NK[e.a].g !== NK[e.b].g }));
  const visN = (o) => S.shown[o.g];
  const visE = (e) => S.kinds[e.t] && visN(e.A) && visN(e.B);
  const anchors = () => cfg.anchors(cfg.groups.filter((g) => S.shown[g.id]).map((g) => g.id), S.W, S.H);
  for (const e of NE) { e.el = svgEl('line', { 'stroke-linecap': 'round' }); eg.appendChild(e.el); }
  for (const o of NN) {
    o.el = svgEl('g', { class: 'nd', tabindex: '0', role: 'button', 'aria-label': `${o.n.label}, ${groupLabel(o.g)}` });
    o.el.dataset.k = o.k;
    o.hit = svgEl('circle', { fill: 'transparent' });
    o.dot = svgEl('circle', {});
    o.el.append(o.hit, o.dot);
    ng.appendChild(o.el);
  }
  const chips = () => {
    q('[data-row=kinds]').innerHTML = cfg.kinds.map((t) => `<button data-kind="${t}" aria-pressed="${S.kinds[t]}">${lineSample(KIND[t].dash)}${esc(KIND[t].label)} <span class="ui-num ui-muted">${NE.filter((e) => e.t === t).length}</span></button>`).join('');
    q('[data-row=groups]').innerHTML = cfg.groups.map((g) => `<button data-show="${g.id}" aria-pressed="${S.shown[g.id]}"><i style="background:${g.color}"></i>${esc(g.label)} <span class="ui-num ui-muted">${NN.filter((o) => o.g === g.id).length}</span></button>`).join('');
  };

  function simulate(ticks, alpha) {
    const vis = NN.filter(visN), es = NE.filter(visE), an = anchors();
    for (const o of NN) o.deg = 0;
    for (const e of es) { e.A.deg++; e.B.deg++; }
    for (const o of vis) o.r = cfg.radius ? cfg.radius(o) : Math.min(12, 3.5 + Math.sqrt(o.deg) * 1.15);
    const s = Math.min(S.W, S.H) / 620, charge = (cfg.charge || 110) * s * s;
    for (let t = 0; t < ticks; t++) {
      for (let i = 0; i < vis.length; i++) {
        const a = vis[i];
        for (let j = i + 1; j < vis.length; j++) {
          const b = vis[j];
          const dx = b.x - a.x, dy = b.y - a.y, d2 = dx * dx + dy * dy || 0.01, d = Math.sqrt(d2), min = a.r + b.r + 5;
          if (d2 > 40000 * s * s && d >= min) continue;
          let f = (charge / d2) * alpha;
          if (d < min) f += ((min - d) / d) * 0.5;
          a.vx -= dx * f; a.vy -= dy * f; b.vx += dx * f; b.vy += dy * f;
        }
      }
      for (const e of es) {
        const [rest, k] = PHYS[e.t], dx = e.B.x - e.A.x, dy = e.B.y - e.A.y, d = Math.sqrt(dx * dx + dy * dy) || 0.01;
        const f = ((d - rest * s) / d) * k * alpha;
        e.A.vx += dx * f; e.A.vy += dy * f; e.B.vx -= dx * f; e.B.vy -= dy * f;
      }
      for (const o of vis) {
        const A = an[o.g] || { x: S.W / 2, y: S.H / 2, a: null }, g = (cfg.pull || 0.06) * (A.a == null ? 0.5 : 1) * alpha;
        o.vx += (A.x - o.x) * g; o.vy += (A.y - o.y) * g;
        if (o.fx != null) { o.x = o.fx; o.y = o.fy; o.vx = o.vy = 0; continue; }
        o.vx *= 0.55; o.vy *= 0.55; o.x += o.vx; o.y += o.vy;
        o.x = clamp(o.x, o.r + 2, S.W - o.r - 2); o.y = clamp(o.y, o.r + 2, S.H - o.r - 16);
      }
      alpha = Math.max(0.02, alpha * 0.985);
    }
  }

  function hood() {
    if (S.path && S.path.length) return { nodes: new Set(S.path.map((p) => p.k)), edges: new Set(S.path.filter((p) => p.e).map((p) => p.e)) };
    const c = S.sel || S.hover;
    if (!c) return null;
    const depth = S.sel ? S.depth : 1, nodes = new Set([c]), edges = new Set();
    let front = new Set([c]);
    for (let d = 0; d < depth; d++) {
      const next = new Set();
      for (const e of NE) {
        if (!visE(e)) continue;
        for (const [x, y] of [[e.a, e.b], [e.b, e.a]]) if (front.has(x)) { edges.add(e); if (!nodes.has(y)) { nodes.add(y); next.add(y); } }
      }
      front = next;
    }
    return { nodes, edges };
  }

  function paint() {
    const H = hood(), focus = H != null;
    const heavy = new Set(NE.filter((e) => visE(e) && cfg.heavy(e)).sort((a, b) => (b.n || 0) - (a.n || 0)).slice(0, 30));
    for (const e of NE) {
      const v = visE(e);
      e.el.style.display = v ? '' : 'none';
      if (!v) continue;
      const hot = focus ? H.edges.has(e) : heavy.has(e);
      const w = e.t === 'uses' ? Math.min(3.5, 0.8 + Math.log2(1 + e.n) * 0.45) : 1;
      e.el.setAttribute('x1', e.A.x); e.el.setAttribute('y1', e.A.y); e.el.setAttribute('x2', e.B.x); e.el.setAttribute('y2', e.B.y);
      e.el.setAttribute('stroke', hot ? 'var(--chart-1)' : 'var(--border)');
      e.el.setAttribute('stroke-width', hot ? (S.path ? 2.5 : w + 0.4) : (focus ? 0.8 : w * 0.8));
      if (KIND[e.t].dash) e.el.setAttribute('stroke-dasharray', KIND[e.t].dash); else e.el.removeAttribute('stroke-dasharray');
      if (hot) eg.appendChild(e.el);
    }
    for (const o of NN) {
      const v = visN(o);
      o.el.style.display = v ? '' : 'none';
      if (!v) continue;
      const on = H && H.nodes.has(o.k);
      o.el.setAttribute('transform', `translate(${o.x},${o.y})`);
      o.hit.setAttribute('r', o.r + 5);
      o.dot.setAttribute('r', o.r);
      o.dot.setAttribute('fill', !focus || on ? cfg.color(o) : 'var(--chart-context)');
      o.dot.setAttribute('stroke', o.k === S.sel ? 'var(--foreground)' : (S.path && on ? 'var(--chart-1)' : 'var(--background)'));
      o.dot.setAttribute('stroke-width', o.k === S.sel || (S.path && on) ? 2 : 1);
    }
    const vis = NN.filter(visN), few = S.W < 560;
    let lab = focus ? vis.filter((o) => H.nodes.has(o.k)) : [...vis].sort((a, b) => b.deg - a.deg || b.r - a.r).slice(0, few ? 6 : cfg.labels || 12);
    lab = lab.sort((a, b) => (b.k === S.sel) - (a.k === S.sel) || (S.path ? 0 : b.deg - a.deg)).slice(0, few ? 14 : 40);
    lg.innerHTML = '';
    const boxes = [];
    for (const o of lab) {
      const w = o.n.label.length * 6.1, right = o.x + o.r + 4 + w > S.W && o.x - o.r - 4 - w >= 0;
      const bx = { x0: right ? o.x - o.r - 4 - w : o.x + o.r + 4, y0: o.y - 7, y1: o.y + 7 };
      bx.x1 = bx.x0 + w;
      if (boxes.some((b) => bx.x0 < b.x1 && bx.x1 > b.x0 && bx.y0 < b.y1 && bx.y1 > b.y0)) continue;
      boxes.push(bx);
      const t = svgEl('text', { x: right ? o.x - o.r - 4 : o.x + o.r + 4, y: o.y + 4, 'text-anchor': right ? 'end' : 'start' });
      if (focus && o.k !== S.sel && !S.path) t.setAttribute('class', 'dim');
      t.textContent = o.n.label;
      lg.appendChild(t);
    }
    if (!focus) {
      const an = anchors(), out = cfg.labelOut || 0.17;
      for (const g of cfg.groups) {
        const A = an[g.id];
        if (!S.shown[g.id] || !A || A.a == null) continue;
        const x = clamp(A.x + Math.cos(A.a) * S.W * out, 4, S.W - 4), y = clamp(A.y + Math.sin(A.a) * S.H * out, 12, S.H - 22);
        const t = svgEl('text', { x, y, 'text-anchor': x < S.W * 0.25 ? 'start' : x > S.W * 0.75 ? 'end' : 'middle', class: 'dim big' });
        t.textContent = g.label;
        lg.appendChild(t);
      }
    }
    pathBtn.disabled = !S.sel;
    pathBtn.textContent = S.pathMode ? 'Pick a target' : 'Find path';
    hint.textContent = S.pathMode ? `Click another node to trace a path from ${NK[S.sel].n.label}. Esc cancels.`
      : 'Drag to pin a node where you drop it; Clear releases every pin. Click a node for its neighborhood.';
  }

  function bfs(from, to) {
    const prev = { [from]: null }, queue = [from];
    while (queue.length) {
      const x = queue.shift();
      if (x === to) break;
      for (const e of NE) {
        if (!visE(e)) continue;
        const y = e.a === x ? e.b : e.b === x ? e.a : null;
        if (y && !(y in prev)) { prev[y] = { x, e }; queue.push(y); }
      }
    }
    if (!(to in prev)) return [];
    const out = [];
    for (let k = to; k; k = prev[k] ? prev[k].x : null) out.unshift({ k, e: prev[k] ? prev[k].e : null });
    return out;
  }
  const detail = () => (S.path ? renderPathDetail(S.path) : S.sel ? renderDetail(S.sel) : cfg.overview(api));
  const click = (k) => {
    if (S.pathMode && S.sel && k !== S.sel) { S.path = bfs(S.sel, k); S.pathMode = false; paint(); detail(); return; }
    if (k === S.sel && !S.path) { S.sel = null; S.pathMode = false; paint(); detail(); return; }
    api.select(k);
  };

  // Drag, hover, click, keys, search and filters.
  const pt = (ev) => { const p = svg.createSVGPoint(); p.x = ev.clientX; p.y = ev.clientY; return p.matrixTransform(svg.getScreenCTM().inverse()); };
  let drag = null, frames = 0, raf = 0;
  const loop = () => { simulate(1, 0.22); paint(); frames--; raf = frames > 0 || drag ? requestAnimationFrame(loop) : 0; };
  const kick = (n) => { frames = Math.max(frames, n); if (reduceMotion) { simulate(n, 0.3); paint(); frames = 0; return; } if (!raf) raf = requestAnimationFrame(loop); };
  svg.addEventListener('pointerdown', (ev) => {
    const g = ev.target.closest('.nd');
    if (!g) return;
    const p = pt(ev);
    drag = { o: NK[g.dataset.k], x0: p.x, y0: p.y, moved: false };
    svg.setPointerCapture(ev.pointerId);
  });
  svg.addEventListener('pointermove', (ev) => {
    if (drag) {
      const p = pt(ev);
      if (!drag.moved && Math.hypot(p.x - drag.x0, p.y - drag.y0) < 4) return;
      drag.moved = true; drag.o.fx = p.x; drag.o.fy = p.y; kick(2);
      return;
    }
    const g = ev.target.closest && ev.target.closest('.nd'), k = g ? g.dataset.k : null;
    if (k !== S.hover) { S.hover = k; if (!S.sel && !S.path) paint(); }
  });
  const end = () => { if (!drag) return; const { o, moved } = drag; drag = null; if (moved) kick(40); else click(o.k); };
  svg.addEventListener('pointerup', end);
  svg.addEventListener('pointercancel', end);
  svg.addEventListener('pointerleave', () => { if (!drag && S.hover) { S.hover = null; if (!S.sel) paint(); } });
  svg.addEventListener('keydown', (ev) => { const g = ev.target.closest('.nd'); if (g && (ev.key === 'Enter' || ev.key === ' ')) { click(g.dataset.k); ev.preventDefault(); } });
  q('[data-row=kinds]').addEventListener('click', (ev) => {
    const b = ev.target.closest('[data-kind]');
    if (!b) return;
    S.kinds[b.dataset.kind] = !S.kinds[b.dataset.kind];
    S.path = null; chips(); simulate(60, 0.35); kick(30); detail();
  });
  q('[data-row=groups]').addEventListener('click', (ev) => {
    const b = ev.target.closest('[data-show]');
    if (!b) return;
    S.shown[b.dataset.show] = !S.shown[b.dataset.show];
    if (S.sel && !S.shown[NK[S.sel].g]) { S.sel = null; S.pathMode = false; }
    S.path = null; chips(); simulate(90, 0.5); kick(30); detail();
  });
  const seg = q('.ui-seg');
  const setDepth = (v) => { S.depth = Number(v); for (const b of seg.querySelectorAll('button')) b.setAttribute('aria-selected', b.dataset.value === String(v)); paint(); };
  seg.addEventListener('change', (ev) => setDepth(ev.detail.value));
  seg.addEventListener('click', (ev) => { const b = ev.target.closest('button[data-value]'); if (b) setDepth(b.dataset.value); });
  pathBtn.addEventListener('click', () => { S.pathMode = !S.pathMode; paint(); });
  q('[data-act=clear]').addEventListener('click', () => {
    const pinned = NN.some((o) => o.fx != null);
    for (const o of NN) { o.fx = null; o.fy = null; }
    S.sel = null; S.path = null; S.pathMode = false; paint(); detail();
    if (pinned) kick(60);
  });
  const input = q('input'), res = q('.nres');
  const matches = () => { const s = input.value.trim().toLowerCase(); return s ? NN.filter((o) => o.n.label.toLowerCase().includes(s)).slice(0, 8) : []; };
  input.addEventListener('input', () => {
    const m = matches();
    res.hidden = !m.length;
    res.innerHTML = m.map((o) => `<button data-k="${esc(o.k)}">${dot(cfg.color(o))} ${esc(o.n.label)} <span class="ui-muted">${esc(groupLabel(o.g))}</span></button>`).join('');
  });
  input.addEventListener('keydown', (ev) => {
    if (ev.key === 'Enter') { const m = matches(); if (m.length) { api.select(m[0].k); res.hidden = true; } }
    if (ev.key === 'Escape') { input.value = ''; res.hidden = true; }
  });
  res.addEventListener('click', (ev) => { const b = ev.target.closest('[data-k]'); if (b) { api.select(b.dataset.k); res.hidden = true; input.value = ''; } });

  const api = {
    S, NN, NE, visN, visE,
    has: (k) => !!NK[k],
    show(resized) {
      const W = Math.round(host.clientWidth) || 800;
      const H = Math.round(W < 560 ? W * 1.25 : clamp(W * 0.62, 480, 720));
      if (!S.laid) {
        S.W = W; S.H = H;
        const an = anchors();
        for (const o of NN) { const A = an[o.g] || { x: W / 2, y: H / 2 }; o.x = A.x + (rnd() - 0.5) * 80; o.y = A.y + (rnd() - 0.5) * 80; }
        simulate(320, 1);
        S.laid = true;
      } else if (resized && (W !== S.W || H !== S.H)) {
        for (const o of NN) { o.x *= W / S.W; o.y *= H / S.H; if (o.fx != null) { o.fx = o.x; o.fy = o.y; } }
        S.W = W; S.H = H;
        simulate(80, 0.3);
      }
      svg.setAttribute('viewBox', `0 0 ${S.W} ${S.H}`);
      svg.setAttribute('height', S.H);
      svg.setAttribute('aria-label', cfg.label);
      chips(); paint(); detail();
    },
    select(k) {
      const o = NK[k];
      if (!o) return;
      if (!S.shown[o.g]) { S.shown[o.g] = true; simulate(80, 0.4); chips(); }
      S.sel = k; S.path = null; S.pathMode = false;
      paint(); detail();
    },
    startPath() { if (S.sel) { S.pathMode = true; paint(); } },
    trace(a, b) { S.sel = a; S.pathMode = false; S.path = bfs(a, b); paint(); detail(); return S.path; },
    escape() { if (S.pathMode) S.pathMode = false; else { S.sel = null; S.path = null; } paint(); detail(); },
  };
  return api;
}

// ---------- Text ----------
const md = (s) => esc(s || '').replace(/`([^`]+)`/g, '<code>$1</code>');
const layerOf = (k) => split(k)[0];
const metaFor = (k, here) => (layerOf(k) === here ? '' : VIEW_LABEL[layerOf(k)]);

// Neighbors of one key, merged per other key, with every kind and direction they connect by.
function neighbors(ck) {
  const by = {};
  for (const e of ADJ[ck] || []) {
    const out = e.a === ck, other = out ? e.b : e.a;
    if (other === ck) continue;
    const o = (by[other] ||= { k: other, w: 0, kinds: [] });
    o.w += e.n || 1;
    o.kinds.push({ t: e.t, out, n: e.n || 0, label: e.label || '' });
  }
  return Object.values(by).sort((a, b) => b.w - a.w);
}

function egoSvg(ck, nb) {
  const shown = nb.slice(0, 18).sort((a, b) => layerIndex(a.k) - layerIndex(b.k) || b.w - a.w);
  const W = 600, H = 290, cx = W / 2, cy = H / 2 - 4, rx = 150, ry = 104, max = Math.max(1, ...shown.map((o) => o.w));
  let lines = '', nodes = '';
  shown.forEach((o, i) => {
    const a = -Math.PI / 2 + (i * 2 * Math.PI) / Math.max(shown.length, 1), x = cx + rx * Math.cos(a), y = cy + ry * Math.sin(a);
    const main = o.kinds.slice().sort((p, q) => q.n - p.n)[0], c = colorOf(o.k), r = 4 + 5 * Math.sqrt(o.w / max);
    const w = (0.8 + 2.6 * Math.sqrt(o.w / max)).toFixed(2), dash = KIND[main.t].dash;
    lines += `<line x1="${cx}" y1="${cy}" x2="${x.toFixed(1)}" y2="${y.toFixed(1)}" stroke="${c}" stroke-opacity="0.6" stroke-width="${w}"${dash ? ` stroke-dasharray="${dash}"` : ''} stroke-linecap="round"/>`;
    const cos = Math.cos(a), anchor = cos > 0.25 ? 'start' : cos < -0.25 ? 'end' : 'middle';
    const lx = x + (anchor === 'start' ? r + 4 : anchor === 'end' ? -r - 4 : 0), ly = y + (anchor === 'middle' ? (Math.sin(a) < 0 ? -r - 5 : r + 12) : 4);
    nodes += `<g data-go="${esc(o.k)}" tabindex="0" role="button" aria-label="${esc(nodeOf(o.k).label)}"><circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="${(r + 6).toFixed(1)}" fill="transparent" stroke="none"/>` +
      `<circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="${r.toFixed(1)}" fill="${c}" stroke="var(--background)"/>` +
      `<text x="${lx.toFixed(1)}" y="${ly.toFixed(1)}" text-anchor="${anchor}" class="dim">${esc(trunc(nodeOf(o.k).label, 22))}</text></g>`;
  });
  const n = nodeOf(ck), more = nb.length - shown.length;
  return `<svg class="ego" viewBox="0 0 ${W} ${H}" role="img" aria-label="${esc(n.label)} and its ${shown.length} strongest links">${lines}` +
    `<circle cx="${cx}" cy="${cy}" r="11" fill="${colorOf(ck)}" stroke="var(--foreground)" stroke-width="2"/>` +
    `<text x="${cx}" y="${cy + 26}" text-anchor="middle" class="big">${esc(trunc(n.label, 30))}</text>${nodes}` +
    (more > 0 ? `<text x="${W - 4}" y="${H - 4}" text-anchor="end" class="dim">${more} more below</text>` : '') + '</svg>';
}

// ---------- Detail ----------
const D = $('detail');
function renderDetail(k) {
  const ck = canon(...split(k)), n = nodeOf(k), here = layerOf(k), nb = neighbors(ck);
  const usesOut = nb.reduce((s, o) => s + o.kinds.filter((x) => x.t === 'uses' && x.out).reduce((a, x) => a + x.n, 0), 0);
  const usesIn = nb.reduce((s, o) => s + o.kinds.filter((x) => x.t === 'uses' && !x.out).reduce((a, x) => a + x.n, 0), 0);
  const r = reach(ck), reached = Object.keys(r).length;
  const grp = byLayer[here].groups.find((g) => g.id === n.group);
  let h = `<div class="dtop${nb.length ? '' : ' solo'}"><div class="dtext"><div class="ui-label">${esc(VIEW_LABEL[here])}${grp ? ` · ${esc(grp.label)}` : ''}</div>` +
    `<div class="dtitle">${dot(colorOf(k), 10)}${esc(n.label)}</div>` +
    `<div class="dstats"><span><b>${nb.length}</b> linked</span><span><b>${usesOut.toLocaleString()}</b> uses out</span><span><b>${usesIn.toLocaleString()}</b> uses in</span><span><b>${reached}</b> other layer${reached === 1 ? '' : 's'} reached</span></div>` +
    `<div class="dsum">${md(n.summary)}</div>${n.detail ? `<div class="ddet">${md(n.detail)}</div>` : ''}<div class="acts">`;
  if (view !== here && !(view === 'lanes' && here === 'modules')) h += `<button class="ui-btn outline sm" data-open="${esc(k)}">Open in ${esc(VIEW_LABEL[here])}</button>`;
  if (view !== 'connections' && here !== 'lanes') h += `<button class="ui-btn outline sm" data-conn="${esc(ck)}">Show in Connections</button>`;
  h += `<button class="ui-btn outline sm" data-path="${esc(ck)}">Find a path from here</button></div></div>`;
  if (nb.length) h += `<div>${egoSvg(ck, nb)}</div>`;
  h += '</div><div class="dcols">';
  for (const K of KINDS) {
    // A shared file has no direction, so its list merges both edge directions under one title.
    const symmetric = K.t === 'same', match = (x, out) => x.t === K.t && (symmetric || x.out === out);
    for (const out of symmetric ? [true] : [true, false]) {
      const items = nb.filter((o) => o.kinds.some((x) => match(x, out))).map((o) => {
        const xs = o.kinds.filter((x) => match(x, out)), cnt = xs.reduce((a, x) => a + x.n, 0), label = xs.map((x) => x.label).filter(Boolean).join(', ');
        return { k: o.k, w: cnt || 1, color: colorOf(o.k), count: cnt ? `${cnt.toLocaleString()}×` : '',
          html: keyLink(o.k, metaFor(o.k, here)) + (label ? `<div class="file">${esc(trunc(label, 90))}</div>` : '') };
      }).sort((a, b) => b.w - a.w);
      if (!items.length) continue;
      h += relList(esc(K.titles[out ? 0 : 1]), items, K.t === 'uses' || K.t === 'in');
    }
  }
  if (n.files && n.files.length) h += `<div><div class="ui-label">Files <span class="ui-num">${n.files.length}</span></div><div class="list">${n.files.map((f) => `<span class="file">${esc(f)}</span>`).join('')}</div></div>`;
  D.innerHTML = h + '</div>';
}
function renderPathDetail(path) {
  if (!path.length) { D.innerHTML = '<div class="ui-caption">No path joins these two with the connections shown. Turn on more kinds or layers and try again.</div>'; return; }
  let h = `<div class="ui-label">Path of ${path.length - 1} step${path.length === 2 ? '' : 's'}, crossing ${new Set(path.map((p) => layerOf(p.k))).size} layer${new Set(path.map((p) => layerOf(p.k))).size === 1 ? '' : 's'}</div><div class="ptrail">`;
  path.forEach((p) => {
    if (p.e) { const K = KIND[p.e.t], fwd = p.e.b === p.k; h += `<div class="pk">${lineSample(K.dash)} ${esc(K.verbs[fwd ? 0 : 1])}${p.e.n ? ` ${p.e.n}×` : ''}${p.e.label ? ` · ${esc(trunc(p.e.label, 60))}` : ''}</div>`; }
    h += `<div>${keyLink(p.k, VIEW_LABEL[layerOf(p.k)])}</div>`;
  });
  D.innerHTML = h + '</div>';
}
function connOverview() {
  const cross = EDGES.filter((e) => e.t === 'uses' && layerOf(e.a) !== layerOf(e.b) && layerOf(e.a) !== 'modules').sort((a, b) => b.n - a.n).slice(0, 14);
  const deg = Object.keys(ADJ).filter((k) => layerOf(k) !== 'modules').map((k) => ({ k, w: neighbors(k).length })).sort((a, b) => b.w - a.w).slice(0, 14);
  const layerReach = NL.filter((l) => l.id !== 'modules').map((l) => {
    const r = {};
    for (const n of l.nodes) for (const [ol, c] of Object.entries(reach(`${l.id}|${n.id}`))) if (ol !== 'modules') r[ol] = (r[ol] || 0) + c;
    return { l, r };
  });
  let h = '<div class="dcols">';
  h += relList('Heaviest uses across layers', cross.map((e) => ({ w: e.n, color: LCOL[layerOf(e.a)], count: `${e.n}×`, html: `${keyLink(e.a)} <span class="ui-muted">uses</span> ${keyLink(e.b)}` })), true);
  h += relList('Most connected steps', deg.map((o) => ({ w: o.w, color: colorOf(o.k), count: o.w, html: keyLink(o.k, VIEW_LABEL[layerOf(o.k)]) })), true);
  h += relList('Where each layer reaches', layerReach.map(({ l, r }) => ({ w: sum(r), count: sum(r).toLocaleString(),
    html: `<button class="link" data-view="${l.id}">${dot(LCOL[l.id])}${esc(l.label)}</button> <span class="ui-muted">${Object.entries(r).sort((a, b) => b[1] - a[1]).slice(0, 3).map(([ol]) => esc(VIEW_LABEL[ol])).join(', ')}</span>` })), true);
  D.innerHTML = h + '</div>';
}
function modOverview() {
  const inUse = {};
  for (const e of EDGES) if (e.t === 'uses' && layerOf(e.a) === 'modules' && layerOf(e.b) === 'modules') inUse[e.b] = (inUse[e.b] || 0) + e.n;
  const used = Object.entries(inUse).sort((a, b) => b[1] - a[1]).slice(0, 12);
  const busy = byLayer.modules.nodes.slice().sort((a, b) => b.c90 - a.c90).slice(0, 12);
  let h = '<div class="dcols">';
  h += relList('Most used, confirmed by Kast', used.map(([k, n]) => ({ w: n, color: colorOf(k), count: `${n.toLocaleString()}×`, html: keyLink(k) })), true);
  h += relList('Most commits in 90 days', busy.map((n) => ({ w: n.c90, color: ACOL[n.group], count: n.c90, html: keyLink(`modules|${n.id}`, AREAS.find((g) => g.id === n.group).label) })), true);
  h += relList('Areas', AREAS.map((g) => { const ms = byLayer.modules.nodes.filter((n) => n.group === g.id); return { w: ms.length, color: ACOL[g.id], count: ms.length, html: `${dot(ACOL[g.id])}${esc(g.label)} <span class="ui-muted">${esc(g.summary)}</span>` }; }), true);
  D.innerHTML = h + '</div>';
}

// ---------- Network configs ----------
const NETCFG = {
  connections: () => ({
    label: 'Network of every traced step, colored by layer', placeholder: 'Find a step or module', labels: 14,
    keys: NL.flatMap((l) => l.nodes.map((n) => `${l.id}|${n.id}`)),
    groups: NL.map((l) => ({ id: l.id, label: l.label, color: LCOL[l.id], on: l.id !== 'modules' })),
    groupOf: layerOf, kinds: ['uses', 'flow', 'same', 'in', 'dep'], kindsOn: ['uses', 'flow', 'same', 'in', 'dep'],
    anchors: (ids, W, H) => ring(ids, W, H, 0.27), color: (o) => LCOL[o.g], heavy: (e) => e.t === 'uses' && e.cross, overview: connOverview,
  }),
  modules: () => ({
    label: 'Gradle modules, colored by area and sized by 90-day commits', placeholder: 'Find a module', labels: 18, charge: 240, pull: 0.05, labelOut: 0.15,
    keys: byLayer.modules.nodes.map((n) => `modules|${n.id}`),
    groups: AREAS.map((g) => ({ id: g.id, label: g.label, color: ACOL[g.id] })),
    groupOf: (k) => modFacts[split(k)[1]].group, kinds: ['uses', 'dep'], kindsOn: ['uses', 'dep'],
    radius: (o) => 4 + 9 * Math.sqrt(o.n.c90 / o.n.top),
    anchors: (ids, W, H) => ring(ids, W, H, 0.3), color: (o) => ACOL[o.g], heavy: (e) => e.t === 'uses', overview: modOverview,
  }),
};

// ---------- Flow views ----------
const flowSel = {};
const FL = $('flow'), GR = $('groups'), FE = $('fedges'), RAIL = $('rail');
const flowKey = (lid, id) => `${lid}|${id}`;
function flowEdges(L) {
  const out = L.edges.map((e) => ({ a: e.from, b: e.to, t: L.id === 'lanes' ? 'dep' : 'flow', n: 0, label: e.label || '' }));
  if (L.id !== 'lanes') for (const e of EDGES) if (e.t === 'uses' && layerOf(e.a) === L.id && layerOf(e.b) === L.id) out.push({ a: split(e.a)[1], b: split(e.b)[1], t: 'uses', n: e.n, label: `uses ${e.n}×` });
  if (L.id === 'lanes') for (const e of EDGES) if (e.t === 'uses' && layerOf(e.a) === 'modules' && layerOf(e.b) === 'modules' && L.byId[split(e.a)[1]] && L.byId[split(e.b)[1]]) out.push({ a: split(e.a)[1], b: split(e.b)[1], t: 'uses', n: e.n, label: `uses ${e.n}×` });
  return out;
}
function reachBar(ck, max) {
  const r = Object.entries(reach(ck)).sort((a, b) => layerIndex(`${a[0]}|`) - layerIndex(`${b[0]}|`)), t = sum(Object.fromEntries(r));
  if (!t) return '<span class="reach">self-contained</span>';
  const w = 16 + 64 * Math.log1p(t) / Math.log1p(max);
  return `<span class="reach"><span class="rbar" style="width:${w.toFixed(0)}px">${r.map(([ol, c]) => `<span style="width:${((c / t) * 100).toFixed(1)}%;background:${LCOL[ol]}" title="${esc(VIEW_LABEL[ol])} ${c}"></span>`).join('')}</span>${r.length} layer${r.length === 1 ? '' : 's'}</span>`;
}
function renderFlow() {
  const L = byLayer[view], cols = L.columns, max = Math.max(1, ...L.nodes.map((n) => sum(reach(canon(L.id, n.id)))));
  const nodeHtml = (n) => `<button class="node" data-k="${esc(n.id)}" aria-pressed="false"><span class="nl">${dot(LCOL[L.id])}${esc(n.label)}</span>` +
    (n.sub ? `<span class="ns">${esc(n.sub)}</span>` : '') + reachBar(canon(L.id, n.id), max) + '</button>';
  let h = cols ? `<div class="colhead"><div></div><div style="--cols:${cols.length}">${cols.map((c) => `<div class="ui-label">${esc(c)}</div>`).join('')}</div></div>` : '';
  for (const g of L.groups) {
    const ns = L.order.filter((n) => n.group === g.id);
    h += `<div class="group"><div class="ghead"><div class="gname">${esc(g.label)} <span class="ui-num">${ns.length}</span></div>${g.summary ? `<div class="gsum">${md(g.summary)}</div>` : ''}</div>`;
    h += cols ? `<div class="gnodes cols" style="--cols:${cols.length}">${cols.map((_, ci) => `<div class="cell">${ns.filter((n) => n.col === ci).map(nodeHtml).join('')}</div>`).join('')}</div>`
      : `<div class="gnodes">${ns.map(nodeHtml).join('')}</div>`;
    h += '</div>';
  }
  GR.innerHTML = h;
  FL.setAttribute('aria-label', `${L.label} steps`);
  $('legend').innerHTML = `<span>${dot(LCOL[L.id])}${esc(L.label)} step</span>` +
    `<span>${lineSample('', 'var(--muted-foreground)')}${L.id === 'lanes' ? 'Gradle dependency' : 'authored flow'}</span><span>${lineSample('4 3', 'var(--muted-foreground)')}uses, confirmed by Kast</span>` +
    `<span>Bar under a step: its links into other layers, colored ${NL.filter((l) => l.id !== L.id && !(L.id === 'lanes' && l.id === 'modules')).map((l) => `${dot(LCOL[l.id])}${esc(l.label)}`).join(' ')}</span>`;
  if (!flowSel[L.id] || !L.byId[flowSel[L.id]]) flowSel[L.id] = L.defaultNode && L.byId[L.defaultNode] ? L.defaultNode : L.order[0].id;
  selectFlow(flowSel[L.id], false);
}
function drawFlowEdges() {
  const L = byLayer[view], sel = flowSel[L.id], fr = FL.getBoundingClientRect(), es = flowEdges(L);
  const rect = (id) => { const el = GR.querySelector(`.node[data-k="${CSS.escape(id)}"]`); if (!el) return null; const r = el.getBoundingClientRect(); return { x: r.left - fr.left, y: r.top - fr.top, w: r.width, h: r.height }; };
  const maxN = Math.max(1, ...es.map((e) => e.n));
  let h = '', labels = '';
  for (const e of es) {
    const A = rect(e.a), B = rect(e.b);
    if (!A || !B) continue;
    const hot = e.a === sel || e.b === sel, ac = { x: A.x + A.w / 2, y: A.y + A.h / 2 }, bc = { x: B.x + B.w / 2, y: B.y + B.h / 2 };
    let d, mx, my;
    if (Math.abs(ac.y - bc.y) < Math.max(A.h, B.h) / 2) {
      const fwd = bc.x > ac.x, x1 = fwd ? A.x + A.w : A.x, x2 = fwd ? B.x - 2 : B.x + B.w + 2, bend = Math.min(26, Math.abs(x2 - x1) / 3);
      d = `M${x1},${ac.y} C${x1 + (fwd ? bend : -bend)},${ac.y} ${x2 - (fwd ? bend : -bend)},${bc.y} ${x2},${bc.y}`; mx = (x1 + x2) / 2; my = ac.y - 4;
      if (Math.abs(x2 - x1) < 140) mx = null;
    } else {
      const down = bc.y > ac.y, y1 = down ? A.y + A.h : A.y, y2 = down ? B.y - 2 : B.y + B.h + 2, bend = Math.max(18, Math.abs(y2 - y1) / 2);
      d = `M${ac.x},${y1} C${ac.x},${y1 + (down ? bend : -bend)} ${bc.x},${y2 - (down ? bend : -bend)} ${bc.x},${y2}`; mx = (ac.x + bc.x) / 2; my = (y1 + y2) / 2;
    }
    const uses = e.t === 'uses', w = uses ? 0.8 + 2.2 * Math.sqrt(e.n / maxN) : 1.1;
    h += `<path d="${d}" fill="none" stroke="${hot ? 'var(--chart-1)' : 'var(--muted-foreground)'}" stroke-opacity="${hot ? 1 : sel ? 0.18 : 0.4}" stroke-width="${(hot ? w + 0.6 : w).toFixed(2)}"${uses ? ' stroke-dasharray="4 3"' : ''} marker-end="url(#${hot ? 'ahs' : 'ah'})"/>`;
    if (hot && e.t === 'flow' && e.label && mx != null && fr.width > 560) labels += `<text x="${mx.toFixed(1)}" y="${my.toFixed(1)}" text-anchor="middle" class="elabel">${esc(trunc(e.label, 34))}</text>`;
  }
  FE.innerHTML = h + labels;
}
function renderRail(L, id) {
  const ck = canon(L.id, id), r = reach(ck), n = L.byId[id];
  const others = NL.filter((l) => l.id !== L.id && !(L.id === 'lanes' && l.id === 'modules')), max = Math.max(1, ...others.map((l) => r[l.id] || 0));
  RAIL.innerHTML = `<div class="rt">Where ${esc(trunc(n.label, 26))} reaches</div>` + others.map((l) => {
    const c = r[l.id] || 0, s = c ? 8 + 20 * Math.sqrt(c / max) : 10;
    return `<button class="rb" data-rail="${l.id}" data-empty="${!c}"${c ? '' : ' disabled'}><span class="bub" style="width:${s.toFixed(0)}px;height:${s.toFixed(0)}px;background:${LCOL[l.id]}"></span><span><span class="rl">${esc(l.label)}</span><span class="rc">${c ? `${c.toLocaleString()} uses and links` : 'no links'}</span></span></button>`;
  }).join('');
}
function selectFlow(id, focus = true) {
  const L = byLayer[view];
  flowSel[L.id] = id;
  const near = new Set();
  for (const e of flowEdges(L)) { if (e.a === id) near.add(e.b); if (e.b === id) near.add(e.a); }
  for (const b of GR.querySelectorAll('.node')) {
    const k = b.dataset.k;
    b.classList.toggle('sel', k === id); b.classList.toggle('near', near.has(k)); b.classList.toggle('far', k !== id && !near.has(k));
    b.setAttribute('aria-pressed', k === id);
    if (k === id && focus) b.focus({ preventScroll: true });
  }
  const i = L.order.findIndex((n) => n.id === id), g = L.groups.find((x) => x.id === L.byId[id].group);
  $('step').textContent = `Step ${i + 1} of ${L.order.length} · ${g.label}`;
  $('prev').disabled = i === 0; $('next').disabled = i === L.order.length - 1;
  renderRail(L, id);
  drawFlowEdges();
  renderDetail(flowKey(L.id, id));
}
GR.addEventListener('click', (ev) => { const b = ev.target.closest('.node'); if (b) selectFlow(b.dataset.k); });
const stepBy = (d) => { const L = byLayer[view], i = L.order.findIndex((n) => n.id === flowSel[L.id]), j = clamp(i + d, 0, L.order.length - 1); if (j !== i) selectFlow(L.order[j].id); };
$('prev').addEventListener('click', () => stepBy(-1));
$('next').addEventListener('click', () => stepBy(1));
RAIL.addEventListener('click', (ev) => {
  const b = ev.target.closest('[data-rail]');
  if (!b) return;
  const ck = canon(view, flowSel[view]), best = neighbors(ck).filter((o) => layerOf(o.k) === b.dataset.rail)[0];
  if (best) go(best.k, true);
});

// ---------- Navigation ----------
function go(k, leave = false) {
  const lid = layerOf(k), id = split(k)[1];
  if (!leave && view === 'connections' && nets.connections && nets.connections.has(k)) { nets.connections.select(k); return; }
  if (!leave && view === 'modules' && lid === 'modules') { nets.modules.select(k); return; }
  if (!leave && view === lid && byLayer[view].byId[id]) { selectFlow(id); return; }
  if (!leave && view === 'lanes' && lid === 'modules' && byLayer.lanes.byId[id]) { selectFlow(id); return; }
  open(lid, id);
}
function open(lid, id) {
  if (lid === 'modules' || lid === 'connections') { setView(lid); if (id) nets[lid].select(`${lid === 'connections' ? '' : 'modules|'}${id}`); return; }
  flowSel[lid] = id; setView(lid);
}
function toConnections(ck, path) {
  setView('connections');
  const net = nets.connections;
  if (layerOf(ck) === 'modules') net.S.shown.modules = true;
  net.select(ck);
  if (path) net.startPath();
}
D.addEventListener('click', (ev) => {
  const t = ev.target.closest('[data-go],[data-open],[data-conn],[data-path],[data-more],[data-view]');
  if (!t) return;
  if (t.dataset.go) go(t.dataset.go);
  else if (t.dataset.open) { const [lid, id] = split(t.dataset.open); open(lid, id); }
  else if (t.dataset.conn) toConnections(t.dataset.conn, false);
  else if (t.dataset.path) toConnections(t.dataset.path, true);
  else if (t.dataset.view) setView(t.dataset.view);
  else if (t.hasAttribute('data-more')) { for (const r of t.previousElementSibling.querySelectorAll('.rr[hidden]')) r.hidden = false; t.remove(); }
});
D.addEventListener('keydown', (ev) => { const g = ev.target.closest('g[data-go]'); if (g && (ev.key === 'Enter' || ev.key === ' ')) { go(g.dataset.go); ev.preventDefault(); } });

// ---------- Tabs and layout ----------
const TABS = $('tabs');
TABS.innerHTML = '<button class="tourbtn" data-tour><i data-icon="play" class="sm"></i>Take the tour</button>' + VIEW_IDS.map((v) => `<button data-v="${v}" aria-pressed="false">${v === 'connections' ? '<i style="background:var(--chart-1)"></i>' : `<i style="background:${LCOL[v]}"></i>`}${esc(VIEW_LABEL[v])}</button>`).join('');
TABS.addEventListener('click', (ev) => {
  if (ev.target.closest('[data-tour]')) { showStop(0); return; }
  const b = ev.target.closest('[data-v]');
  if (b) setView(b.dataset.v);
});

// ---------- Guided tour ----------
// Each narrative layer's hub is the step that reaches the most other traced layers; its sentence is computed from the mined edges.
const NARR = NL.filter((l) => l.id !== 'modules');
const hubOf = (l) => {
  const scored = l.nodes.map((n) => {
    const r = Object.entries(reach(`${l.id}|${n.id}`)).filter(([ol]) => ol !== 'modules').sort((a, b) => b[1] - a[1]);
    return { n, r, w: r.reduce((s, x) => s + x[1], 0) };
  });
  return scored.sort((a, b) => b.r.length - a.r.length || b.w - a.w)[0];
};
const listWords = (xs) => (xs.length < 2 ? xs.join('') : `${xs.slice(0, -1).join(', ')}, and ${xs[xs.length - 1]}`);
const mostUsed = (() => {
  const inUse = {};
  for (const e of EDGES) if (e.t === 'uses' && layerOf(e.a) === 'modules' && layerOf(e.b) === 'modules') inUse[e.b] = (inUse[e.b] || 0) + e.n;
  return Object.entries(inUse).sort((a, b) => b[1] - a[1])[0];
})();
const HUBS = Object.fromEntries(NARR.map((l) => [l.id, hubOf(l)]));
const TOUR = [
  { view: 'connections', title: 'Kast, as connected layers',
    text: () => `Each dot is one step of how Kast works, colored by the layer it belongs to: ${listWords(NARR.map((l) => l.label.toLowerCase()))}. ${NET.takeaway} The tour visits each layer, then traces how they join up.` },
  { view: 'modules', key: `modules|${split(mostUsed[0])[1]}`, title: 'The code is 50 Gradle modules',
    text: () => `Node size is commits in the last 90 days and color is the area of the build. Solid lines are Gradle dependencies; dashed lines are uses Kast confirmed in the code. The selected module, ${split(mostUsed[0])[1]}, is the one other modules use most: ${mostUsed[1].toLocaleString()} times.` },
  { view: 'lanes', key: `lanes|${byLayer.lanes.defaultNode}`, title: 'Every semantic domain has the same shape',
    text: () => `Each row is one domain, such as symbols, relations or queries. Read it left to right: a contract, the service that implements it, then the IntelliJ adapter that runs it inside the IDE. A hatched cell means the domain has no module in that role.` },
  ...NARR.map((l, i) => {
    const h = HUBS[l.id];
    return { view: l.id, key: `${l.id}|${h.n.id}`, title: l.label,
      text: () => `${l.order.length} steps in ${l.groups.length} stages, read top to bottom. ${h.n.label} reaches furthest: it links into ${h.r.length} other layer${h.r.length === 1 ? '' : 's'}` +
        (h.r.length ? `, most strongly ${byLayer[h.r[0][0]].label.toLowerCase()}.` : '.') + (i === 0 ? ' The colored bar under each step shows which layers it links into.' : '') };
  }),
  { view: 'connections', trace: [`${NARR[0].id}|${HUBS[NARR[0].id].n.id}`, `${NARR[NARR.length - 1].id}|${HUBS[NARR[NARR.length - 1].id].n.id}`], title: 'How the layers join up',
    text: (p) => p.length ? `The shortest chain from ${nodeOf(p[0].k).label} to ${nodeOf(p[p.length - 1].k).label} takes ${p.length - 1} hop${p.length === 2 ? '' : 's'} through ${new Set(p.map((x) => layerOf(x.k))).size} layers; each link is listed below with what it is. Click any step to explore its neighborhood, or use Find path between any two.`
      : `No chain joins ${nodeOf(TOUR[TOUR.length - 1].trace[0]).label} and ${nodeOf(TOUR[TOUR.length - 1].trace[1]).label} with the connections shown. Click any step to explore its neighborhood.` },
];
const TB = $('tour');
let stopAt = -1;
function showStop(i) {
  stopAt = clamp(i, 0, TOUR.length - 1);
  const s = TOUR[stopAt], color = s.view === 'connections' ? 'var(--chart-1)' : LCOL[s.view];
  setView(s.view);
  let p = [];
  if (s.view === 'connections') {
    const net = nets.connections;
    if (s.trace) p = net.trace(...s.trace); else net.escape();
  } else if (s.view === 'modules') nets.modules.select(s.key);
  else selectFlow(split(s.key)[1], false);
  TB.hidden = false;
  TB.innerHTML = `<div class="th"><i style="background:${color}"></i>Tour · stop ${stopAt + 1} of ${TOUR.length}</div>` +
    `<div class="tt">${esc(s.title)}</div><div class="tx">${esc(s.text(p))}</div>` +
    `<div class="tnav"><button class="ui-btn outline sm" data-t="-1"${stopAt === 0 ? ' disabled' : ''}>Back</button>` +
    `<button class="ui-btn sm" data-t="1">${stopAt === TOUR.length - 1 ? 'Finish' : 'Next'}</button><button class="ui-btn ghost sm" data-t="end">End tour</button>` +
    `<div class="tdots">${TOUR.map((x, j) => `<button data-j="${j}" aria-label="Stop ${j + 1}: ${esc(x.title)}"${j === stopAt ? ' aria-current="step"' : ''} class="${j < stopAt ? 'done' : ''}" style="background:${x.view === 'connections' ? 'var(--chart-1)' : LCOL[x.view]}"></button>`).join('')}</div></div>`;
  const sel = s.view === 'connections' || s.view === 'modules' ? null : GR.querySelector('.node.sel');
  const behavior = reduceMotion ? 'auto' : 'smooth';
  if (sel) sel.scrollIntoView({ block: 'center', behavior }); else window.scrollTo({ top: 0, behavior });
}
// Whether this browser has already met the tour. The sandbox a visual runs in may refuse storage,
// so every access goes through these two boundary functions and a refusal is its own case.
const TOUR_KEY = 'kast-project-map.tour';
const TourMemory = { SEEN: 'seen', UNSEEN: 'unseen', UNAVAILABLE: 'unavailable' };
function readTourMemory() {
  try { return localStorage.getItem(TOUR_KEY) === TourMemory.SEEN ? TourMemory.SEEN : TourMemory.UNSEEN; }
  catch (e) { if (e instanceof DOMException) return TourMemory.UNAVAILABLE; throw e; }
}
function rememberTour() {
  try { localStorage.setItem(TOUR_KEY, TourMemory.SEEN); }
  catch (e) { if (!(e instanceof DOMException)) throw e; }
}
const endTour = () => { stopAt = -1; TB.hidden = true; rememberTour(); };
TB.addEventListener('click', (ev) => {
  const b = ev.target.closest('[data-t],[data-j]');
  if (!b) return;
  if (b.dataset.j) showStop(Number(b.dataset.j));
  else if (b.dataset.t === 'end') endTour();
  else if (b.dataset.t === '1' && stopAt === TOUR.length - 1) endTour();
  else showStop(stopAt + Number(b.dataset.t));
});
function setView(v) {
  if (v !== view) { view = v; render(); }
}
function render() {
  for (const b of TABS.querySelectorAll('button')) b.setAttribute('aria-pressed', b.dataset.v === view);
  const isNet = view === 'connections' || view === 'modules';
  $('view-connections').hidden = view !== 'connections';
  $('view-modules').hidden = view !== 'modules';
  $('view-flow').hidden = isNet;
  const meta = view === 'connections' ? NET : byLayer[view];
  $('title').textContent = meta.takeaway;
  $('sub').textContent = meta.sub;
  if (isNet) { nets[view] ||= makeNet($(`view-${view}`), NETCFG[view]()); nets[view].show(false); }
  else renderFlow();
}
document.addEventListener('keydown', (ev) => {
  if (ev.target.closest('input,textarea')) return;
  if (ev.key === 'Escape' && nets[view]) nets[view].escape();
  if (view === 'connections' || view === 'modules') return;
  if (ev.key === 'ArrowRight' || ev.key === 'ArrowDown') { stepBy(1); ev.preventDefault(); }
  if (ev.key === 'ArrowLeft' || ev.key === 'ArrowUp') { stepBy(-1); ev.preventDefault(); }
});
let lastW = 0;
new ResizeObserver(() => {
  const w = document.body.clientWidth;
  if (w === lastW) return;
  lastW = w;
  if (nets[view]) nets[view].show(true); else if (byLayer[view]) drawFlowEdges();
}).observe(document.body);
render();
// A newcomer lands on the first tour stop once; a browser that has seen it opens on the map.
// Without storage the page cannot tell, so it keeps showing the tour.
switch (readTourMemory()) {
  case TourMemory.SEEN: break;
  case TourMemory.UNSEEN: showStop(0); rememberTour(); break;
  case TourMemory.UNAVAILABLE: showStop(0); break;
}
