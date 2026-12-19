// Address -> lat/lon for permits whose route starts or ends at an address (CA "ORIGIN: 457 Parr Blvd, Richmond, CA").
// Free, no key: US Census geocoder first, OpenStreetMap Nominatim as a fallback. Runs on the user's computer.
const CENSUS = process.env.OSL_CENSUS || 'https://geocoding.geo.census.gov';
const NOMINATIM = process.env.OSL_NOMINATIM || 'https://nominatim.openstreetmap.org';

const cache = new Map();

/** A street address: house number, street, then a comma ("515 ILLINOIS AVE, MAUMEE", "N9172 COUNTY RD W, BEAVER DAM") */
export function looksLikeAddress(s) {
  return /^\s*[A-Z]?\d{1,6}\s+[A-Z0-9][\w .'-]{2,},\s*\S/i.test(String(s || '')) && !/\b(MP|mi of|Line|Border)\b/i.test(s);
}

async function getJson(url, headers = {}, tries = 2) {
  for (let i = 0; i < tries; i++) { const r = await getOnce(url, headers); if (r) return r }
  return null;
}

async function getOnce(url, headers) {
  const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), 15000);
  try { const r = await fetch(url, { headers, signal: ctl.signal }); return r.ok ? await r.json() : null }
  catch { return null } finally { clearTimeout(t) }
}

/** @returns {Promise<{lat:number, lon:number, source:string}|null>} */
export async function geocode(address, stateCode = '') {
  let q = String(address).replace(/\s+/g, ' ').replace(/(\s*,)+/g, ',').replace(/,?\s*USA$/i, '').replace(/,$/, '').trim();
  if (stateCode && !new RegExp(',\\s*' + stateCode + '\\b').test(q)) q += ', ' + stateCode;
  if (cache.has(q)) return cache.get(q);
  let res = null;
  const c = await getJson(`${CENSUS}/geocoder/locations/onelineaddress?address=${encodeURIComponent(q)}&benchmark=Public_AR_Current&format=json`);
  const m = c?.result?.addressMatches?.[0];
  if (m && isFinite(m.coordinates?.y)) res = { lat: +m.coordinates.y, lon: +m.coordinates.x, source: 'census' };
  if (!res) {
    const n = await getJson(`${NOMINATIM}/search?format=json&limit=1&countrycodes=us&q=${encodeURIComponent(q)}`, { 'User-Agent': 'OSL-permit-bot/1.0' });
    if (n?.[0]) res = { lat: +n[0].lat, lon: +n[0].lon, source: 'osm' };
  }
  cache.set(q, res);
  return res;
}
