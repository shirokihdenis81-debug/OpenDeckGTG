// Road graph of one state for routing along the permit's roads.
// Nodes are way points (1e-5 degrees); ways that touch between points are tied together.

const MI_PER_DEG = 69.0;

/** distance in miles between two points in 1e-5 degrees */
export function miles(la1, lo1, la2, lo2) {
  const k = Math.cos(((la1 + la2) / 2) * 1e-5 * Math.PI / 180);
  return Math.hypot((la2 - la1) * 1e-5, (lo2 - lo1) * 1e-5 * k) * MI_PER_DEG;
}

class Heap {
  constructor() { this.k = []; this.v = [] }
  get size() { return this.k.length }
  push(key, val) {
    const k = this.k, v = this.v; let i = k.length; k.push(key); v.push(val);
    while (i) { const p = (i - 1) >> 1; if (k[p] <= key) break; k[i] = k[p]; v[i] = v[p]; i = p }
    k[i] = key; v[i] = val;
  }
  pop() {
    const k = this.k, v = this.v, top = v[0], tk = k[0];
    const lk = k.pop(), lv = v.pop();
    if (k.length) {
      let i = 0; const n = k.length;
      for (;;) {
        const l = 2 * i + 1, r = l + 1; let m = i, mk = lk;
        if (l < n && k[l] < mk) { m = l; mk = k[l] }
        if (r < n && k[r] < mk) { m = r; mk = k[r] }
        if (m === i) break;
        k[i] = k[m]; v[i] = v[m]; i = m;
      }
      k[i] = lk; v[i] = lv;
    }
    this.lastKey = tk;
    return top;
  }
}

export class Graph {
  constructor(map) {
    this.map = map;
    const id = new Map(), LA = [], LO = [];
    const node = (la, lo) => { const key = (la + 9e6) * 4e7 + (lo + 2e7); let i = id.get(key); if (i === undefined) { i = LA.length; id.set(key, i); LA.push(la); LO.push(lo) } return i };
    const ea = [], eb = [], el = [], ew = [];
    const edge = (a, b, len, w) => { ea.push(a); eb.push(b); el.push(len); ew.push(w) };
    this.wayNodes = [];
    map.ways.forEach((w, wi) => {
      const p = w.pts, ns = [];
      let prev = node(p[0], p[1]); ns.push(prev);
      for (let j = 2; j < p.length; j += 2) {
        const c = node(p[j], p[j + 1]); if (c === prev) continue;
        edge(prev, c, miles(p[j - 2], p[j - 1], p[j], p[j + 1]), wi); prev = c; ns.push(c);
      }
      this.wayNodes.push(ns);
    });
    this.LA = Int32Array.from(LA); this.LO = Int32Array.from(LO);
    const N = LA.length;
    // segment grid (cells of 0.005 degrees) to find roads that touch between their points
    const C = 500, grid = new Map(), cell = (la, lo) => Math.floor(la / C) * 100000 + Math.floor(lo / C) + 50000;
    const segCount = ea.length;
    for (let s = 0; s < segCount; s++) {
      const a = ea[s], b = eb[s], n = Math.max(1, Math.ceil(Math.max(Math.abs(LA[b] - LA[a]), Math.abs(LO[b] - LO[a])) / (C / 2)));
      let last = -1;
      for (let j = 0; j <= n; j++) {
        const k = cell(LA[a] + (LA[b] - LA[a]) * j / n, LO[a] + (LO[b] - LO[a]) * j / n);
        if (k === last) continue; last = k;
        const g = grid.get(k); if (g) { if (g[g.length - 1] !== s) g.push(s) } else grid.set(k, [s]);
      }
    }
    this.grid = grid; this.cell = cell; this.C = C;
    this.ea = ea; this.eb = eb; this.el = el; this.ew = ew;
    const deg = new Uint16Array(N);
    for (let s = 0; s < segCount; s++) { deg[ea[s]]++; deg[eb[s]]++ }
    this.deg = deg;   // before ties: a degree-1 node is a real dead end or the state border
    // a way end that lies on another way between its points (map simplification): tie it to that segment
    for (const ns of this.wayNodes) for (const e of [ns[0], ns[ns.length - 1]]) {
      if (deg[e] > 1) continue;
      const h = this.nearSeg(LA[e], LO[e], 0.03, s => ea[s] !== e && eb[s] !== e);
      if (!h) continue;
      const [d, s] = h;
      edge(e, ea[s], d + miles(LA[e], LO[e], LA[ea[s]], LO[ea[s]]), -1);
      edge(e, eb[s], d + miles(LA[e], LO[e], LA[eb[s]], LO[eb[s]]), -1);
    }
    // adjacency (both directions)
    const M = ea.length, off = new Int32Array(N + 1);
    for (let s = 0; s < M; s++) { off[ea[s] + 1]++; off[eb[s] + 1]++ }
    for (let i = 0; i < N; i++) off[i + 1] += off[i];
    const to = new Int32Array(2 * M), len = new Float32Array(2 * M), way = new Int32Array(2 * M), fill = off.slice(0, N);
    for (let s = 0; s < M; s++) {
      let k = fill[ea[s]]++; to[k] = eb[s]; len[k] = el[s]; way[k] = ew[s];
      k = fill[eb[s]]++; to[k] = ea[s]; len[k] = el[s]; way[k] = ew[s];
    }
    this.off = off; this.to = to; this.len = len; this.way = way; this.N = N;
  }

  /** nearest segment to a point within R miles: [dist, segment, footLat, footLon] or null */
  nearSeg(la, lo, R, ok = () => true) {
    const { LA, LO, ea, eb, C } = this, m = Math.ceil((R / MI_PER_DEG * 1e5) / C) + 1;
    const cla = Math.floor(la / C), clo = Math.floor(lo / C), k = Math.cos(la * 1e-5 * Math.PI / 180);
    let best = null, bd = R; const seen = new Set();
    for (let i = -m; i <= m; i++) for (let j = -m; j <= m; j++) {
      const g = this.grid.get((cla + i) * 100000 + (clo + j) + 50000); if (!g) continue;
      for (const s of g) {
        if (seen.has(s) || !ok(s)) continue; seen.add(s);
        const a = ea[s], b = eb[s];
        const ax = LO[a] * k, ay = LA[a], bx = LO[b] * k, by = LA[b], px = lo * k, py = la;
        const dx = bx - ax, dy = by - ay, L = dx * dx + dy * dy;
        let u = L ? ((px - ax) * dx + (py - ay) * dy) / L : 0; u = Math.max(0, Math.min(1, u));
        const fla = ay + u * dy, flo = (ax + u * dx) / k, d = miles(la, lo, fla, flo);
        if (d < bd) { bd = d; best = [d, s, fla, flo] }
      }
    }
    return best;
  }

  /** nearest node to a point within R miles, preferring nodes of the given ways */
  nearestNode(la, lo, R = 5, ok) {
    const h = this.nearSeg(la, lo, R, ok ? s => ok(this.ew[s]) : undefined);
    if (!h) return -1;
    const s = h[1], a = this.ea[s], b = this.eb[s];
    return miles(la, lo, this.LA[a], this.LO[a]) <= miles(la, lo, this.LA[b], this.LO[b]) ? a : b;
  }

  /**
   * Shortest paths from one node. weight(way) multiplies an edge's length (ways off the permit route cost more).
   * Stops once the real length passes maxMiles. Returns {dist (weighted), real (miles), prev}.
   */
  dijkstra(src, weight, maxMiles) {
    const dist = new Map([[src, 0]]), real = new Map([[src, 0]]), prev = new Map();
    const h = new Heap(); h.push(0, src);
    const { off, to, len, way } = this;
    while (h.size) {
      const u = h.pop(), d = h.lastKey;
      if (d > dist.get(u)) continue;
      const ru = real.get(u); if (ru > maxMiles) continue;
      for (let k = off[u]; k < off[u + 1]; k++) {
        const v = to[k], nd = d + len[k] * weight(way[k]);
        const dv = dist.get(v);
        if (dv === undefined || nd < dv) { dist.set(v, nd); real.set(v, ru + len[k]); prev.set(v, u); h.push(nd, v) }
      }
    }
    return { dist, real, prev };
  }

  pathTo(res, src, dst) {
    if (!res.prev.has(dst) && dst !== src) return null;
    const out = [];
    for (let u = dst; u !== undefined; u = res.prev.get(u)) { out.push(u); if (u === src) break }
    return out.reverse();
  }
}
