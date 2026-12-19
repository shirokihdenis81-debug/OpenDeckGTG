// Places the permit's maneuvers on the state road map, without Claude:
// each maneuver is a junction of the road before it and the road after it, and the miles between
// maneuvers (from the permit) pick the right junction when two roads meet more than once.
import { roadIds } from './roads.js';
import { Graph, miles } from './graph.js';
import { BBOX, neighborOf } from './states.js';

const BORDER = /state\s*line|border|\bline\b/i;

/** Route as a road sequence from a text route line (AR, MO, WI "START ON ..., ..., END ON ...", CT "84 WEST- 91 SOUTH-"). */
export function routeLineSteps(t, code, map) {
  const has = id => map && map.has(id);
  const bare = n => ['I', 'US', 'S'].map(c => c + +n).find(has) || '';
  // NE: "Detailed Routing: START I-80 W MP DOUGLAS 455.31;END I-80 MP KIMBALL 0.00" (mileposts give the miles; MP 0 is the state line)
  const det = t.match(/Detailed Routing:\s+(.+)/);
  if (det && /\bMP\b/.test(det[1])) {
    const steps = []; let cum = 0, prev = null;
    for (const part of det[1].split(';')) {
      const mp = part.match(/\bMP\s+.*?(\d+(?:\.\d+)?)\s*$/), id = roadIds(part.replace(/\bMP\b.*$/, ''), code)[0];
      if (!id) continue;
      const v = mp ? parseFloat(mp[1]) : null;
      if (prev && cum != null) cum = prev.id === id && v != null && prev.v != null ? +(cum + Math.abs(v - prev.v)).toFixed(2) : null;
      const name = part.replace(/^\s*(START|END)\s+/i, '').replace(/\s+MP\b.*$/, '').trim();
      const end = /^\s*END\b/i.test(part), start = !steps.length;
      steps.push({ road: name, text: (start ? 'Start on ' : end ? 'End on ' : 'Take ') + name + (v === 0 ? ' at the state line' : ''), cum, border: v === 0, start, end });
      prev = { id, v };
    }
    if (steps.length > 1) return { steps, mode: 'after' };
  }
  // "START ON ..., ..., END ON ..." (AR, MO, WI, IA, NE); label lines such as "Authorized Route:" may sit inside it
  let m = null;
  {
    const i = t.search(/START ON\s/);
    if (i >= 0) {
      const lines = t.slice(i).split('\n'), take = [];
      let ended = false;
      for (const l of lines) {
        if (/^\s*[A-Za-z ]{3,30}:\s*$/.test(l)) continue;
        if (ended) { const open = (take.join(' ').match(/\(/g) || []).length - (take.join(' ').match(/\)/g) || []).length; if ((open > 0 || /BORDER|STATE LINE|\bLINE\b/i.test(l)) && take.length < 12) take.push(l); else break; continue }
        take.push(l); if (/END ON/.test(l)) ended = true; if (take.length > 12) break;
      }
      if (ended) m = [null, take.join('\n')];
    }
  }
  if (m) {
    const s = m[1].replace(/\s*\n\s*/g, ' ');
    // split on commas outside parentheses
    const parts = []; let depth = 0, cur = '';
    for (const ch of s) { if (ch === '(') depth++; if (ch === ')') depth--; if (ch === ',' && depth <= 0) { parts.push(cur); cur = '' } else cur += ch }
    parts.push(cur);
    const steps = []; let last = '';
    parts.forEach((p, i) => {
      const txt = p.trim(); const id = roadIds(txt.replace(/^(START|END) ON\s+/i, ''), code)[0];
      const first = i === 0, end = /^END ON/i.test(txt);
      if (!id) return;
      const name = txt.replace(/^(START|END) ON\s+/i, '').replace(/\(.*$/, '').replace(/\s+AT\s+.*$/i, '').trim();
      const nb = neighborOf(txt, code);
      if (first) steps.push({ road: name, text: 'Start on ' + name + (BORDER.test(txt) ? ' at the state line' : ''), border: BORDER.test(txt), start: true, nb });
      else if (end) steps.push({ road: name, text: 'End on ' + name + (BORDER.test(txt) ? ' at the state line' : ''), border: BORDER.test(txt), end: true, nb });
      else if (id !== last) steps.push({ road: name, text: 'Take ' + name + ((txt.match(/\((IN [^)]*)\)/i) || [])[1] ? ' (' + txt.match(/\((IN [^)]*)\)/i)[1].toLowerCase() + ')' : '') });
      last = id;
    });
    if (steps.length > 1) return { steps, mode: 'after' };
  }
  // CT: "Authorized Routes: 84 WEST- 5/15 CHARTER OAK BRIDGE- 91 SOUTH- ..."
  m = t.match(/Authorized Routes:\s+([\s\S]+?)\n\s*(?:RESTRICTIONS|[A-Z][A-Z ]{8,}\n)/);
  if (m) {
    const o = (t.match(/Trip Origin:\s+(.+)/) || [])[1] || '', d = (t.match(/Trip Destination:\s+(.+)/) || [])[1] || '';
    const parts = m[1].replace(/\s*\n\s*/g, ' ').split(/-\s+|-$/).map(x => x.trim()).filter(Boolean);
    const steps = []; let last = '';
    parts.forEach((p, i) => {
      const n = p.match(/^(\d{1,4})(?:\/\d+)?\s*(.*)$/); const id = n ? bare(n[1]) : roadIds(p, code)[0]; if (!id || id === last) return;
      const name = (id.startsWith('I') ? 'I-' + id.slice(1) : id.startsWith('US') ? 'US-' + id.slice(2) : code + '-' + id.slice(1)) + (n && n[2] ? ' ' + n[2] : '');
      steps.push(i === 0 ? { road: name, text: 'Start on ' + name + (BORDER.test(o) ? ' at the ' + o.trim() : ''), border: BORDER.test(o), start: true, nb: neighborOf(o, code) } : { road: name, text: 'Take ' + name });
      last = id;
    });
    if (steps.length > 1) {
      const lr = steps[steps.length - 1].road;
      steps.push({ road: lr, text: 'End on ' + lr + (BORDER.test(d) ? ' at the ' + d.trim() : ''), border: BORDER.test(d), end: true, nb: neighborOf(d, code) });
      return { steps, mode: 'after' };
    }
  }
  // UT: "ROUTING:\nI-80W, US-201W, I-80W US-179S"; CA: "AUTHORIZED HIGHWAYS ...\n* from X - 080E - to NV LINE 80 exit *"
  const list = (t.match(/ROUTING:\s*\n(.+)/) || [])[1] || '';
  const ca = (t.match(/AUTHORIZED HIGHWAYS[^\n]*\n(.+)/) || [])[1] || '';
  const ids = [];
  if (list) for (const x of list.matchAll(/\b(?:I|US|SR|[A-Z]{2})-?\d{1,4}[NSEW]?\b/g)) { const id = roadIds(x[0].replace(/[NSEW]$/, ''), code)[0]; if (id) ids.push([id, x[0]]) }
  if (ca) for (const x of ca.matchAll(/-\s*0*(\d{1,3})([NSEW])\s*-/g)) { const id = bare(x[1]); if (id) ids.push([id, id.replace(/^(I|US|S)/, (q) => q === 'S' ? code + '-' : q + '-') + ' ' + x[2]]) }
  if (ids.length) {
    const o = (t.match(/ORIGIN:\s*(.+?)(?:\s{3,}|$)/m) || [])[1] || '', d = (t.match(/DESTINATION:\s*(.+)/) || [])[1] || '';
    const steps = []; let last = '';
    for (const [id, name] of ids) { if (id === last) continue; steps.push({ road: name, text: (steps.length ? 'Take ' : 'Start on ') + name }); last = id }
    const lr = steps[steps.length - 1].road;
    if (BORDER.test(o)) Object.assign(steps[0], { border: true, nb: neighborOf(o, code), text: steps[0].text + ' at the ' + o.trim() });
    steps.push({ road: lr, text: 'End on ' + lr + (BORDER.test(d) ? ' at the ' + d.trim() : ''), border: BORDER.test(d), end: true, nb: neighborOf(d, code) });
    return { steps, mode: 'after' };
  }
  // PA: "Leg Route Dir SR Miles To Intersection County" table
  const rows = [...t.matchAll(/^\s*(\d{1,2})\s{2,}(\d{4}|CR)\s{2,}(?:([NSEW])\s{2,})?(\d+\.\d+)\s{2,}(.+?)(?:\s{2,}\S+)?\s*$/gm)];
  if (rows.length > 1) {
    const steps = []; let cum = 0, seen = new Set();
    for (const r of rows) {
      if (seen.has(r[1])) continue; seen.add(r[1]);
      cum += parseFloat(r[4]);
      const id = r[2] === 'CR' ? '' : bare(r[2]);
      const name = r[2] === 'CR' ? 'Ramp' : (id.startsWith('I') ? 'I-' : id.startsWith('US') ? 'US-' : code + '-') + +r[2] + (r[3] ? ' ' + r[3] : '');
      steps.push({ road: name, text: 'To ' + r[5].trim(), cum: +cum.toFixed(2) });
    }
    const org = (t.match(/Origin[\s\S]{0,400}/) || [''])[0];
    if (/STATE LINE|BORDER/i.test(org) && steps.length) steps.unshift({ road: steps[0].road, text: 'Start on ' + steps[0].road + ' at the state line', cum: 0, border: true, start: true });
    return { steps, mode: 'before' };
  }
  return { steps: [], mode: 'after' };
}

/** Which roads each point joins. mode 'before': a step's road is the road driven up to it (ProMiles tables); 'after': the road it turns onto. */
function junctions(steps, mode, code, map) {
  // a number the map knows under another class (UT "US-201" is SR-201)
  const fix = x => { if (!x || !map || map.has(x)) return x; const n = x.replace(/^\D+/, ''); return ['I', 'US', 'S'].map(c => c + n).find(y => map.has(y)) || x };
  const id = s => fix(roadIds(s.road, code)[0] || roadIds(s.text, code)[0] || '');
  const r = steps.map(id);
  return steps.map((s, k) => {
    let a, b;
    if (mode === 'before') { a = r[k]; b = r[k + 1] || '' } else { a = r[k - 1] || ''; b = r[k] }
    // a maneuver onto a road named in the text ("Turn right onto US-127")
    const named = roadIds(String(s.text).replace(/toward.*$/i, ''), code).find(x => x !== a);
    if (mode === 'before' && named && (!b || b === a)) b = named;
    if (mode === 'before' && (!b || b === a)) { const tw = roadIds(s.text, code).find(x => x !== a); if (tw) b = tw }
    return { a, b, own: r[k] };
  });
}

/** clusters of points (1e-5 deg) closer than R miles: one representative each */
function cluster(pts, R) {
  const out = [];
  for (const p of pts) if (!out.some(q => miles(p[0], p[1], q[0], q[1]) < R)) out.push(p);
  return out;
}

export class Tracer {
  constructor(map) { this.map = map; this.g = new Graph(map) }

  wayHas(wi, id) { return wi >= 0 && this.map.ways[wi].ids.includes(id) }

  /** nodes where road A meets road B */
  junctionNodes(A, B) {
    const { map, g } = this; const pts = [];
    const wa = map.byId.get(A) || [], setB = new Set(map.byId.get(B) || []);
    if (!wa.length || !setB.size) return [];
    for (const wi of wa) {
      if (setB.has(wi)) continue;
      for (const n of g.wayNodes[wi]) {
        const h = g.nearSeg(g.LA[n], g.LO[n], 0.12, s => setB.has(g.ew[s]));
        if (h) pts.push([g.LA[n], g.LO[n], n, h[0]]);
      }
    }
    // also where road B ends on road A (a way of A and B together, then B leaves)
    for (const wi of setB) {
      if (!map.ways[wi].ids.includes(A)) continue;
      const ns = g.wayNodes[wi];
      for (const n of [ns[0], ns[ns.length - 1]]) {
        for (let k = g.off[n]; k < g.off[n + 1]; k++) { const w = g.way[k]; if (w >= 0 && !map.ways[w].ids.includes(B)) { pts.push([g.LA[n], g.LO[n], n, 0]); break } }
      }
    }
    pts.sort((x, y) => x[3] - y[3]);
    return cluster(pts, 1.5).map(p => p[2]);
  }

  /** dead ends of a road (the state map is cut at the border, so a road crossing it ends there) */
  borderNodes(A, nb) {
    const { map, g } = this; let out = [];
    for (const wi of map.byId.get(A) || []) {
      const ns = g.wayNodes[wi];
      for (const n of [ns[0], ns[ns.length - 1]]) if (g.deg[n] <= 1) out.push([g.LA[n], g.LO[n], n]);
    }
    // near the named neighbour state, when there is one
    const bb = BBOX[nb];
    if (bb) { const pad = 5000, inb = out.filter(p => p[0] >= bb[0] - pad && p[0] <= bb[2] + pad && p[1] >= bb[1] - pad && p[1] <= bb[3] + pad); if (inb.length) out = inb }
    return cluster(out, 3).map(p => p[2]);
  }

  /**
   * steps: [{road,text,cum?,lat?,lon?,border?,start?,end?}], mode 'before'|'after'.
   * Returns the steps with lat, lon and via (road line before each point), plus stats.
   */
  place(steps, mode, code, { finalBorder = false } = {}) {
    const { g, map } = this;
    const J = junctions(steps, mode, code, map);
    let n = steps.length;
    const cand = steps.map((s, k) => {
      const { a, b, own } = J[k];
      let c = [];
      const hint = isFinite(s.lat) && isFinite(s.lon) ? [Math.round(s.lat * 1e5), Math.round(s.lon * 1e5)] : null;
      const border = s.border || (k === 0 && /state line|border/i.test(s.text)) || (k === n - 1 && (finalBorder || /state line|border/i.test(s.text)));
      if (s.pair && map.has(s.pair[0]) && map.has(s.pair[1])) c = this.junctionNodes(s.pair[0], s.pair[1]);
      if (!c.length && a && b && a !== b && map.has(a) && map.has(b)) c = this.junctionNodes(a, b);
      if (!c.length && border) { const r = (k === 0 ? (own || b) : (own || a)); if (r && map.has(r)) {
          c = this.borderNodes(r, s.nb || neighborOf(s.text, code));
          // no neighbour named: the travel direction picks the end of the road ("START I-80 W ... END I-80": the finish is the west end)
          const dirOf = x => { const m = String(x || '').toUpperCase().match(/(?:\b|\d)(NB|SB|EB|WB|NORTH|SOUTH|EAST|WEST|N|S|E|W)\b/); return m ? m[1][0] : '' };
          const dir = dirOf(s.road) || dirOf(steps[k === 0 ? 1 : k - 1]?.road) || dirOf(steps[0]?.road);
          if (c.length > 1 && dir && !(s.nb || neighborOf(s.text, code))) {
            const key = x => (dir === 'N' || dir === 'S' ? g.LA[x] : g.LO[x]) * ((dir === 'N' || dir === 'E') === (k !== 0) ? -1 : 1);
            c = [c.slice().sort((x, y) => key(x) - key(y))[0]];
          }
        } }
      if (hint) {
        const near = c.filter(x => miles(g.LA[x], g.LO[x], hint[0], hint[1]) < (s.exact ? 2 : 15));
        if (near.length) c = near;
        else {
          const rd = [a, b, own].filter(x => x && map.has(x));
          let x = rd.length ? g.nearestNode(hint[0], hint[1], s.exact ? 2 : 8, w => rd.some(id => this.wayHas(w, id))) : -1;
          if (x < 0) x = g.nearestNode(hint[0], hint[1], s.exact ? 1 : 3);
          c = x >= 0 ? [x] : [];
        }
      }
      return c.slice(0, 40);
    });
    const anchors = []; cand.forEach((c, k) => { if (c.length) anchors.push(k) });
    if (!anchors.length) return { steps: [], placed: 0, total: n };
    const roadsBetween = (i, j) => { const s = new Set(); for (let k = i; k <= j; k++) for (const x of [J[k].a, J[k].b, J[k].own]) if (x) s.add(x); return s };
    const C = steps.map(s => (s.cum != null && s.cum !== '' && isFinite(s.cum) ? +s.cum : null));
    const cumOf = k => C[k];
    // dynamic programming over anchors: best[k][i] = cost to reach candidate i of anchor k
    const best = [cand[anchors[0]].map(() => 0)], back = [cand[anchors[0]].map(() => -1)], paths = [null];
    for (let q = 1; q < anchors.length; q++) {
      const ka = anchors[q - 1], kb = anchors[q];
      const ca = cumOf(ka), cb = cumOf(kb);
      const leg = ca != null && cb != null && cb >= ca ? cb - ca : null;
      const R = roadsBetween(ka, kb);
      const ids = [...R];
      const wcache = new Map();
      const weight = w => { if (w < 0) return 1.3; let v = wcache.get(w); if (v === undefined) { const W = map.ways[w]; v = W.ids.some(x => R.has(x)) ? 1 : (W.cls % 2 ? 1.3 : 4); wcache.set(w, v) } return v };
      const cb2 = cand[kb], row = cb2.map(() => Infinity), br = cb2.map(() => -1), pr = cb2.map(() => null);
      cand[ka].forEach((src, i) => {
        if (!isFinite(best[q - 1][i])) return;
        const straight = Math.max(...cb2.map(d => miles(g.LA[src], g.LO[src], g.LA[d], g.LO[d])));
        const max = leg != null ? leg * 1.6 + 8 : straight * 2.5 + 30;
        const res = g.dijkstra(src, weight, max);
        cb2.forEach((dst, j) => {
          let cost;
          const real = res.real.get(dst);
          if (real === undefined) cost = 500 + miles(g.LA[src], g.LO[src], g.LA[dst], g.LO[dst]);
          else { const wd = res.dist.get(dst); cost = (leg != null ? Math.abs(real - leg) : real) + 0.3 * (wd - real) }
          const tot = best[q - 1][i] + cost;
          if (tot < row[j]) { row[j] = tot; br[j] = i; pr[j] = { res, src, ok: real !== undefined } }
        });
      });
      best.push(row); back.push(br); paths.push(pr);
    }
    // back-track
    const pick = new Array(anchors.length);
    let j = best[best.length - 1].indexOf(Math.min(...best[best.length - 1]));
    for (let q = anchors.length - 1; q >= 0; q--) { pick[q] = j; j = back[q][j] }
    const node = anchors.map((k, q) => cand[k][pick[q]]);
    // road line between anchors
    const legs = anchors.map((k, q) => {
      if (!q) return null;
      const p = paths[q][pick[q]];
      if (!p || !p.ok) return null;
      return g.pathTo(p.res, node[q - 1], node[q]);
    });
    const out = steps.map(s => ({ ...s }));
    const at = (k, nd) => { out[k].lat = g.LA[nd] / 1e5; out[k].lon = g.LO[nd] / 1e5 };
    anchors.forEach((k, q) => at(k, node[q]));
    let gaps = 0;
    // points between anchors: along the road line, by their miles
    for (let q = 1; q < anchors.length; q++) {
      const ka = anchors[q - 1], kb = anchors[q], line = legs[q];
      if (!line) { gaps++; continue }
      const acc = [0]; for (let i = 1; i < line.length; i++) acc.push(acc[i - 1] + miles(g.LA[line[i - 1]], g.LO[line[i - 1]], g.LA[line[i]], g.LO[line[i]]));
      const L = acc[acc.length - 1], ca = cumOf(ka), cb = cumOf(kb);
      let lastIdx = 0;
      for (let k = ka + 1; k < kb; k++) {
        const ck = cumOf(k);
        const f = ca != null && cb != null && ck != null && cb > ca ? Math.min(1, Math.max(0, (ck - ca) / (cb - ca))) : (k - ka) / (kb - ka);
        let i = acc.findIndex(x => x >= f * L); if (i < 0) i = line.length - 1;
        at(k, line[i]);
        out[k].via = viaOf(g, line.slice(lastIdx, i + 1)); out[k].line = true; lastIdx = i;
      }
      out[kb].via = viaOf(g, line.slice(lastIdx)); out[kb].line = true;
    }
    // anchors without miles get them from the road line, so a finish given only by the total miles can still be walked to
    for (let q = 1; q < anchors.length; q++) {
      const ka = anchors[q - 1], kb = anchors[q], line = legs[q];
      if (C[kb] != null || C[ka] == null || !line) continue;
      let L = 0; for (let i = 1; i < line.length; i++) L += miles(g.LA[line[i - 1]], g.LO[line[i - 1]], g.LA[line[i]], g.LO[line[i]]);
      C[kb] = +(C[ka] + L).toFixed(2);
    }
    // points before the first / after the last anchor (an address start or finish): walk the road by the permit's miles
    const nodeAt = new Map(anchors.map((k, q) => [k, node[q]]));
    const extend = (k, from, prevNode, back) => {
      const cf = cumOf(from), ck = cumOf(k);
      if (cf == null || ck == null) return false;
      const leg = Math.abs(cf - ck); if (leg > 600) return false;
      // the roads of the two points first (a finish address lies on the last road), then every road around them
      const own = new Set([J[k].own, J[from].own].filter(Boolean));
      const src = nodeAt.get(from);
      if (leg < 0.05) { nodeAt.set(k, src); at(k, src); return true }
      let bestN = -1, res = null;
      for (const R of [own, roadsBetween(Math.min(k, from), Math.max(k, from))]) {
        if (!R.size) continue;
        const weight = w => (w >= 0 && map.ways[w].ids.some(x => R.has(x)) ? 1 : 6);
        res = g.dijkstra(src, weight, leg * 1.3 + 2);
        const tol = leg * 0.12 + 0.3, other = prevNode;
        let bs = Infinity;
        for (const [v, real] of res.real) {
          if (Math.abs(real - leg) > tol) continue;
          const off = res.dist.get(v) - real;
          if (R === own && off / 5 > real * 0.3 + 0.3) continue;   // mostly off the point's own road: try the wider set
          const sc = off * 2 + Math.abs(real - leg) - (other >= 0 ? miles(g.LA[v], g.LO[v], g.LA[other], g.LO[other]) * 0.5 : 0);
          if (sc < bs) { bs = sc; bestN = v }
        }
        if (bestN >= 0) break;
      }
      if (bestN < 0) return false;
      const line = g.pathTo(res, src, bestN);
      nodeAt.set(k, bestN); at(k, bestN);
      if (back) { out[from].via = viaOf(g, line.slice().reverse()); out[from].line = true } else { out[k].via = viaOf(g, line); out[k].line = true }
      return true;
    };
    let first = anchors[0], last = anchors[anchors.length - 1];
    while (last < n - 1) {
      // a step without miles before a finish with miles (UT "Take SR-179" then the address): walk straight to the finish
      let k = last + 1; if (cumOf(k) == null && cumOf(n - 1) != null) k = n - 1;
      if (!extend(k, last, last > first ? nodeAt.get(last - 1) ?? -1 : -1, false)) break;
      for (let j = last + 1; j < k; j++) out[k].text = out[j].text + '; ' + out[k].text;
      out.splice(last + 1, k - last - 1); C.splice(last + 1, k - last - 1); J.splice(last + 1, k - last - 1);
      const d = k - last - 1; n -= d; last++;
      if (d) { for (const [kk, v] of [...nodeAt]) if (kk > last) { nodeAt.delete(kk); nodeAt.set(kk - d, v) } }
    }
    while (first > 0 && extend(first - 1, first, first < last ? nodeAt.get(first + 1) ?? -1 : -1, true)) first--;
    const keep = out.filter((s, k) => k >= first && k <= last);
    const pre = out.slice(0, first).map(s => s.text), post = out.slice(last + 1).map(s => s.text);
    if (pre.length) keep[0].text = [...pre, keep[0].text].join('; ');
    if (post.length) keep[keep.length - 1].text = [keep[keep.length - 1].text, ...post].join('; ');
    keep[0].via = [];
    return { steps: keep, placed: anchors.length, total: n, gaps, extended: (anchors[0] - first) + (last - anchors[anchors.length - 1]) };
  }
}

function viaOf(g, line) {
  const v = []; let last = null;
  for (const nd of line.slice(1, -1)) {
    const p = [g.LA[nd], g.LO[nd]];
    if (last && miles(p[0], p[1], last[0], last[1]) < 0.15) continue;
    v.push([p[0] / 1e5, p[1] / 1e5]); last = p;
  }
  return v;
}
