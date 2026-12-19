// One permit PDF -> .osl route file + Google Maps links.
import { readPdf, parsePermit, isCaution } from './parse.js';
import { loadState, roadIds } from './roads.js';
import { Tracer, routeLineSteps } from './trace.js';
import { claudeRoute } from './claude.js';
import { geocode, looksLikeAddress } from './geocode.js';
import { STATE_NAMES, neighborOf } from './states.js';


let tracer = null;
async function tracerFor(code, mapsDir) {
  if (tracer && tracer.map.code === code) return tracer;
  tracer = null;   // one state graph in memory at a time (Texas alone is about 1 GB)
  const map = await loadState(code, mapsDir);
  tracer = new Tracer(map);
  return tracer;
}

/** a state line ("US-36 IN Line", "I-470;OH;Wheeling") or a junction ("IH0820, 1.8mi N of IH0820 & IH0030") */
function endHint(s, code) {
  if (!s) return null;
  const other = s.match(/;([A-Z]{2});/);
  const border = /\bline\b|border/i.test(s) || (other && other[1] !== code);
  const pair = s.match(/of\s+([A-Z]{1,3}\s?\d+[A-Z]?)\s*&\s*([A-Z]{1,3}\s?\d+)/i);
  const ids = roadIds(s, code);
  return { border, ids, pair: pair ? [roadIds(pair[1], code)[0], roadIds(pair[2], code)[0]].filter(Boolean) : null };
}

/**
 * @returns {Promise<{info, steps, osl, links, notes}>}
 */
export async function processPermit(buf, { mapsDir, apiKey, log = () => {} }) {
  const text = await readPdf(buf);
  const p = parsePermit(text);
  const notes = [];
  if (!p.state_code) throw new UserError('Не понял, из какого штата этот пермит. Сейчас бот знает пермиты AR, CA, CT, GA, IA, IL, IN, MA, MI, MO, NC, NE, NH, NV, OH, OR, PA, SC, TX, UT, WI, WV, WY.');
  const code = p.state_code;
  const tr = await tracerFor(code, mapsDir);
  let steps = p.steps.map(s => ({ ...s })), mode = p.mode, rules = [], source = TEXT_ROUTE.has(code) ? 'line' : 'table';
  if (!steps.length) { const x = routeLineSteps(text, code, tr.map); steps = x.steps; mode = x.mode; source = 'line' }
  let res = null;
  // Claude for permits with only a text route line, when the user gave a key
  if ((source === 'line' || steps.length < 2) && apiKey) {
    try {
      log('claude');
      const v = await claudeRoute(apiKey, text);
      rules = (v.rules || []).filter(Boolean);
      const cs = v.steps.filter(s => isFinite(+s.lat) && isFinite(+s.lon)).map(s => ({ road: s.road || '', text: s.text || '', caution: s.caution || '', cum: isFinite(parseFloat(s.cum)) ? parseFloat(s.cum) : null, lat: +s.lat, lon: +s.lon }));
      if (cs.length >= 2) { res = tr.place(cs, 'before', code); source = 'claude'; if (!p.total_miles && v.total_miles) p.total_miles = v.total_miles }
    } catch (e) { notes.push('Claude не ответил (' + (e.message || e) + '), точки поставлены без него.') }
  }
  if (!res) {
    if (!steps.length) throw new UserError(`Пермит ${p.state} ${p.permit_no} прочитан, но маршрут в нём не нашёлся.` + (apiKey ? '' : ' Для таких пермитов боту нужен ключ Claude API (см. инструкцию).'));
    // the permit's start and finish, when they are a state line or a junction
    if (mode === 'before') {
      const o = endHint((text.match(/Origin:\s*(.+)/) || [])[1], code);
      const fd = (text.match(/Final Destination:\s*(.+)/) || text.match(/Destination:\s*(.+)/) || [])[1];
      const d = endHint(fd, code);
      if (o && (o.border || o.pair) && (o.ids[0] || steps[0].road)) { const os = text.match(/Origin:\s*(.+)/)[1].trim(); steps.unshift({ road: o.ids[0] ? os : steps[0].road, text: 'Start at ' + os, cum: 0, border: o.border && !o.pair, pair: o.pair && o.pair.length === 2 ? o.pair : null }) }
      const last = steps[steps.length - 1];
      if (d && d.pair && d.pair.length === 2) last.pair = d.pair; else if (d && d.border) { last.border = true; last.nb = neighborOf(fd, code) }
    }
    if (steps.length < 2) throw new UserError(`Пермит ${p.state} ${p.permit_no} прочитан, но маршрут в нём не нашёлся.` + (apiKey ? '' : ' Для таких пермитов боту нужен ключ Claude API (см. инструкцию).'));
    await addressEnds(text, steps, mode, code, notes, log);
    // (UT "Utah Miles" does not match the route length on the test permits, so it is not used to walk to an address finish)
    res = tr.place(steps, mode, code);
  }
  if (res.steps.length < 2) throw new UserError(`Пермит ${p.state} ${p.permit_no} прочитан, но дороги маршрута не нашлись на карте штата.`);
  if (res.placed < res.total * 0.5) notes.push(`Точно на развязки встали ${res.placed} из ${res.total} точек, остальные поставлены по милям между ними.`);
  if (res.gaps) notes.push(`В ${res.gaps} местах линия маршрута не построилась по дорогам, проверь их на карте в приложении.`);
  if (source === 'line' && mode === 'after') notes.push('Маршрут в этом пермите записан одной строкой, точки поставлены по названиям дорог. Сверь с пермитом.');
  const info = {
    state: p.state || STATE_NAMES[code] || '', state_code: code, permit_no: p.permit_no || '', valid_from: p.valid_from || '', valid_to: p.valid_to || '',
    width: p.width || '', height: p.height || '', length: p.length || '', weight: p.weight || '', total_miles: p.total_miles ?? '',
  };
  const osl = {
    format: 'osl', version: 1, ...info, rules,
    steps: res.steps.map(s => ({
      road: s.road || '', text: s.text || '', lat: +(+s.lat).toFixed(6), lon: +(+s.lon).toFixed(6),
      via: (s.via || []).map(([a, b]) => [+a.toFixed(5), +b.toFixed(5)]), line: !!s.line, caution: isCaution(s), manual: false,
      ...(s.cum != null && isFinite(parseFloat(s.cum)) ? { cum: parseFloat(s.cum) } : {}),
    })),
  };
  const links = mapsLinks(osl.steps);
  if (!links.length) throw new UserError(`Пермит ${p.state} ${p.permit_no} прочитан, но поставить маршрут на карту не получилось.` + (apiKey ? '' : ' С ключом Claude API бот разберёт такой пермит.'));
  return { info, osl, links, notes, source };
}

// states whose permits give the route only as a line of road names
const TEXT_ROUTE = new Set(['AR', 'CA', 'CT', 'IA', 'MI', 'MO', 'NE', 'UT', 'WI']);

/** A route that starts or ends at a street address: find the address on the map (free geocoder) and pin that end there. */
async function addressEnds(text, steps, mode, code, notes, log) {
  const pick = list => list.map(x => String(x || '').replace(/\s+/g, ' ').trim()).find(looksLikeAddress) || '';
  const g1 = re => (text.match(re) || [])[1];
  // two-column header (UT "From: 1391 JUDSON RD,   To: 353 S SHEEP LN B," with the city a few lines lower)
  const col = (re, side) => {
    const m = text.match(re); if (!m) return '';
    const a = m[1].trim(); if (!/,$/.test(a)) return a;
    const after = text.slice(m.index + m[0].length).split('\n').slice(1, 5).join('\n');
    const cities = [...after.matchAll(/([A-Z][A-Z .'-]+,\s*[A-Z]{2}\s+\d{5})/g)].map(x => x[1].trim());
    const city = side === 'left' ? cities[0] : cities[cities.length - 1];
    return city ? a + ' ' + city : a;
  };
  const first = steps[0], last = steps[steps.length - 1];
  const start = pick([g1(/ORIGIN:\s*(.+?)(?:\s{3,}|$)/im), g1(/Origin:\s*(.+?)(?:\s{3,}|$)/m), col(/\bFrom:\s*(.+?)(?:\s{3,}|$)/m, 'left'), (first.text.match(/ at (.+)$/) || [])[1]]);
  const end = pick([g1(/Final Destination:\s*(.+?)(?:\s{3,}|$)/m), g1(/DESTINATION:\s*(.+?)(?:\s{3,}|$)/im), col(/\bTo:\s*(.+?)(?:\s{3,}|$)/m, 'right'), (last.text.match(/ at (.+)$/) || [])[1]]);
  const pin = async (addr, step, label) => {
    log('geocode ' + addr);
    const p = await geocode(addr, code);
    if (!p) { notes.push(`Не нашёл на карте адрес ${label}: ${addr}.`); return false }
    Object.assign(step, { lat: p.lat, lon: p.lon, exact: true });
    return true;
  };
  if (start && !first.border && !first.pair && !isFinite(first.lat)) {
    if (mode === 'before' && !/^Start/i.test(first.text)) {
      const s0 = { road: first.road, text: 'Start at ' + start, cum: 0 };
      if (await pin(start, s0, 'начала')) steps.unshift(s0);
    } else await pin(start, first, 'начала');
  }
  if (end && !last.border && !last.pair && !isFinite(last.lat)) await pin(end, last, 'финиша');
}

export class UserError extends Error {}

/**
 * Google Maps links for the route. One link takes up to 10 points (start, finish and 8 stops),
 * so a longer route is split into parts that join end to start.
 */
export function mapsLinks(steps, perLink = 10) {
  const pts = [];
  for (const s of steps) {
    const p = [s.lat, s.lon];
    const q = pts[pts.length - 1];
    if (q && Math.hypot(p[0] - q[0], (p[1] - q[1]) * 0.8) < 0.01) continue;   // closer than about half a mile
    pts.push(p);
  }
  const f = p => p[0].toFixed(5) + ',' + p[1].toFixed(5);
  const url = part => 'https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=' + f(part[0]) + '&destination=' + f(part[part.length - 1]) +
    (part.length > 2 ? '&waypoints=' + part.slice(1, -1).map(f).join('%7C') : '');
  if (pts.length < 2) return [];
  // equal parts; each part starts where the previous one ends
  const parts = Math.ceil((pts.length - 1) / (perLink - 1)), size = (pts.length - 1) / parts, out = [];
  for (let k = 0; k < parts; k++) out.push(url(pts.slice(Math.round(k * size), Math.round((k + 1) * size) + 1)));
  return out;
}
