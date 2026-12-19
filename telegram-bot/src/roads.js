// State road maps (OpenStreetMap) from the `maps` branch of the app repository: maps/XX.bin.gz.
// Format: see the README on that branch. Files are cached next to the bot in maps-cache/.
import fs from 'fs';
import path from 'path';
import zlib from 'zlib';

const RAW = 'https://raw.githubusercontent.com/shirokihdenis81-debug/opendeckgtg/maps/maps/';

// two-letter words that are not road prefixes ("in 2 miles", "MP 181", "No. 5")
const NOT_ROADS = new Set(['NO', 'IN', 'AT', 'TO', 'OF', 'MP', 'MM', 'MI', 'FT', 'AM', 'PM', 'BY', 'ON', 'OR', 'EB', 'WB', 'NB', 'SB', 'LN', 'RD', 'ST', 'DR', 'HW', 'CO']);
const STATE_PREFIX = new Set('AL AK AZ AR CA CO CT DE FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY SR SH SL SS FM RM LP'.split(' '));

/**
 * Road numbers in a text, normalized (same rule as the app's Roads.ids):
 * "I-25", "IH0025", "I 25", "Interstate 25" -> "I25"; "US-287", "US 287" -> "US287"; "OH 4", "SR-4", "TX 42", "SH0042" -> "S4", "S42".
 * Frontage roads (IH820WFR) count as their highway. CR/county roads -> "C12".
 */
export function roadIds(text, stateCode = '') {
  const out = [];
  const s = String(text || '').toUpperCase().replace(/INTERSTATE\s+/g, 'I-').replace(/U\.S\.\s*/g, 'US-').replace(/STATE (?:ROUTE|HIGHWAY|RD)\s+/g, 'SR-');
  const re = /\b(IH|I|US|CR|[A-Z]{2})[- ]?0*(\d{1,4})([A-Z]?)(?=\b|[NSEW]{1,2}FR\b|FR\b)/g;
  let m;
  while ((m = re.exec(s))) {
    const p = m[1];
    if (NOT_ROADS.has(p) && p !== stateCode) continue;
    let cls;
    if (p === 'I' || p === 'IH') cls = 'I';
    else if (p === 'US') cls = 'US';
    else if (p === 'CR') cls = 'C';
    else if (STATE_PREFIX.has(p)) cls = 'S';
    else continue;
    const id = cls + m[2];
    if (!out.includes(id)) out.push(id);
  }
  return out;
}

/** OSM ref ("I 70;US 40", "OH 4", "CR 12") -> ids */
export function refIds(ref, stateCode) {
  // business, spur, truck and alternate routes are other roads ("I 57 Business" is not I-57)
  return String(ref || '').split(';').flatMap(r => roadIds(r.trim(), stateCode).map(id => /\b(Business|Bus|BL|BS|Spur|Alt|Alternate|Truck|Byp|Bypass|Conn|Connector|Loop)\b/i.test(r) ? id + 'X' : id));
}

export class StateMap {
  constructor(code, buf) {
    this.code = code;
    const b = zlib.gunzipSync(buf);
    let o = 0;
    const u8 = () => b[o++];
    const i32 = () => { const v = b.readInt32BE(o); o += 4; return v };
    const u16 = () => { const v = b.readUInt16BE(o); o += 2; return v };
    const vint = () => { let r = 0, sh = 0, c; do { c = b[o++]; r += (c & 127) * 2 ** sh; sh += 7 } while (c & 128); return r };
    const zz = v => (v % 2 ? -(v + 1) / 2 : v / 2);
    if (b.toString('latin1', 0, 4) !== 'OSR1') throw new Error('bad map file');
    o = 4;
    const ns = i32(), strs = [];
    for (let i = 0; i < ns; i++) { const n = u16(); strs.push(b.toString('utf8', o, o + n)); o += n }
    this.bbox = [i32(), i32(), i32(), i32()];
    const nw = i32();
    this.ways = [];
    for (let i = 0; i < nw; i++) {
      const cls = u8(), ri = vint(), np = vint();
      const pts = new Int32Array(np * 2);
      let la = 0, lo = 0;
      for (let j = 0; j < np; j++) { la += zz(vint()); lo += zz(vint()); pts[2 * j] = la; pts[2 * j + 1] = lo }
      const ref = ri ? strs[ri - 1] : '';
      // pts: lat, lon pairs in 1e-5 degrees
      this.ways.push({ cls, ref, ids: ref ? refIds(ref, code) : [], pts });
    }
    this.byId = new Map();
    this.ways.forEach((w, i) => { for (const id of w.ids) (this.byId.get(id) || this.byId.set(id, []).get(id)).push(i) });
  }
  has(id) { return this.byId.has(id) }
}

const cache = new Map();
export async function loadState(code, dir) {
  if (cache.has(code)) return cache.get(code);
  const f = path.join(dir, code + '.bin.gz');
  let buf;
  if (fs.existsSync(f)) buf = fs.readFileSync(f);
  else {
    const r = await fetch(RAW + code + '.bin.gz');
    if (!r.ok) throw new Error('map download failed: ' + r.status);
    buf = Buffer.from(await r.arrayBuffer());
    fs.mkdirSync(dir, { recursive: true });
    fs.writeFileSync(f, buf);
  }
  const m = new StateMap(code, buf);
  cache.set(code, m);
  while (cache.size > 3) cache.delete(cache.keys().next().value);
  return m;
}
