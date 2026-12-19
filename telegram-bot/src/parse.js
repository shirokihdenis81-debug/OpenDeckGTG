// Permit reader: the same code as the OSL Map planner (parsePermit / parseSteps), for Node and Bun.
// PDF text is rebuilt line by line from pdf.js positions, so the regexes see the same text as in the planner.
import './polyfill.js';
import pdfjsLib from 'pdfjs-dist/legacy/build/pdf.js';
import pdfjsWorker from 'pdfjs-dist/legacy/build/pdf.worker.js';

// pdf.js runs its worker in this thread (no separate worker file inside the .exe)
globalThis.pdfjsWorker = pdfjsWorker;

export async function readPdf(buf) {
  const doc = await pdfjsLib.getDocument({ data: new Uint8Array(buf), disableFontFace: true, useSystemFonts: false, isEvalSupported: false, verbosity: 0 }).promise;
  const out = [];
  for (let p = 1; p <= doc.numPages; p++) {
    const tc = await (await doc.getPage(p)).getTextContent();
    const rows = new Map();
    for (const it of tc.items) {
      if (!it.str || !it.str.trim()) continue;
      const y = Math.round(it.transform[5] / 3) * 3;
      (rows.get(y) || rows.set(y, []).get(y)).push(it);
    }
    [...rows.keys()].sort((a, b) => b - a).forEach(y => {
      const its = rows.get(y).sort((a, b) => a.transform[4] - b.transform[4]);
      let line = '', end = null;
      for (const it of its) {
        const x = it.transform[4];
        if (end !== null) line += x - end > 8 ? '   ' : (x - end > 1 ? ' ' : '');
        line += it.str; end = x + it.width;
      }
      out.push(line);
    });
    out.push('');
  }
  await doc.destroy();
  return out.join('\n');
}

export const PARSE_STATES = [
  ['AR', 'Arkansas', /Arkansas Department of Transportation/i], ['CT', 'Connecticut', /State of Connecticut/i],
  ['GA', 'Georgia', /GEORGIA SINGLE TRIP PERMIT|Georgia Department of Transportation/i], ['IL', 'Illinois', /Illinois Department of Transportation|Illinois OS\/OW Permit/i],
  ['IN', 'Indiana', /Indiana Department of Revenue/i], ['MA', 'Massachusetts', /Massachusetts|MassDOT/i],
  ['MO', 'Missouri', /Missouri Department of Transportation|MoDOT Permit/i], ['NC', 'North Carolina', /North Carolina DOT|NC Department of Transportation/i],
  ['NH', 'New Hampshire', /State of New Hampshire/i], ['OH', 'Ohio', /STATE OF OHIO|Ohio Department of Transportation/i],
  ['PA', 'Pennsylvania', /PennDOT|Pennsylvania Department of Transportation/i], ['SC', 'South Carolina', /SOUTH CAROLINA DEPARTMENT OF TRANSPORTATION/i],
  ['TX', 'Texas', /Texas Oversize\/Overweight|TxDMV|Texas Department of Motor Vehicles/i], ['WI', 'Wisconsin', /Wisconsin Department of Transportation/i],
  ['WV', 'West Virginia', /WEST VIRGINIA DIVISION OF HIGHWAYS/i],
  // added 19.12 with the planner (batch 3)
 ['CA','California',/STATE OF CALIFORNIA\W+DEPARTMENT OF TRANSPORTATION/i],['IA','Iowa',/iowadot\.gov|Iowa Department of Transportation/i],
 ['MI','Michigan',/Lansing, Michigan|Michigan Department of Transportation/i],['NE','Nebraska',/State of Nebraska Department of Transportation/i],
 ['NV','Nevada',/^\s*Nevada\b[\s\S]{0,80}Department of Transportation/im],['UT','Utah',/UTAH DEPARTMENT OF TRANSPORTATION/i],
 ['WY','Wyoming',/State of Wyoming/i],['OR','Oregon',/oregonorion\.com|Oregon Department of Transportation/i]];

const P_VAL = String.raw`(\d{1,3}\s*(?:'|ft)\s*(?:\d{1,2}(?:\.\d+)?\s*(?:"|''|in)?)?|\d{1,3}-\d\d|LEGAL)`;
const P_DATE = String.raw`(\d{1,2}\/\d{1,2}\/\d{4})`;
const P_ROW = String.raw`^\s*${P_VAL}(?:\s{2,}${P_VAL})+`;

export function parsePermit(t) {
  const L = t.split('\n'), head = t.slice(0, 4000);
  const st = PARSE_STATES.find(s => s[2].test(head)) || [];
  const code = st[0] || '';
  const g = (re, s = t) => { const m = s.match(re); return m ? m.slice(1) : null };
  const cols = l => l.trim().split(/\s{3,}/);
  const clean = v => v == null ? '' : String(v).replace(/\s+/g, ' ').replace(/''/g, '"').trim();
  const lab = (re) => {
    for (let i = 0; i < L.length; i++) {
      const m = L[i].match(new RegExp(re.source + String.raw`\s*` + P_VAL, 'i')); if (m) return clean(m[m.length - 1]);
      if (re.test(L[i]) && !new RegExp(re.source + String.raw`\s*\S`, 'i').test(L[i].replace(/\s+$/, '')) || re.test(L[i]) && new RegExp(re.source + String.raw`\s{3,}[A-Z]`, 'i').test(L[i])) {
        const n = (L[i + 1] || '').match(new RegExp('^\\s*' + P_VAL, 'i')); if (n) return clean(n[1]);
      }
    }
    return '';
  };
  const num = re => { const m = t.match(re); return m ? m[1].replace(/\s+lb.*$/i, '').trim() : '' };
  const grid = (labels, near = [1, -1, 2, 3]) => {
    for (let i = 0; i < L.length; i++) {
      const c = cols(L[i]); const idx = labels.map(x => c.findIndex(y => x.test(y))); if (idx.some(k => k < 0)) continue;
      for (const d of near) { const r = L[i + d]; if (r && new RegExp(P_ROW, 'i').test(r)) { const v = cols(r); return { idx, v, labels: c } } }
    }
    return null;
  };
  const r = { state: st[1] || '', state_code: code, permit_no: '', valid_from: '', valid_to: '', width: '', height: '', length: '', weight: '' };
  const range = g(new RegExp(P_DATE + String.raw`\s*(?:to|through|thru|-|until)\s*` + P_DATE, 'i'));
  if (range) { r.valid_from = range[0]; r.valid_to = range[1] }
  const two = (a, b) => { const x = g(new RegExp(a + String.raw`[:\s_]*` + P_DATE, 'i')), y = g(new RegExp(b + String.raw`[:\s_]*` + P_DATE, 'i')); if (x && y) { r.valid_from = x[0]; r.valid_to = y[0] } };
  r.width = lab(/Overall Width:/) || lab(/Max\.? Width:/) || lab(/\bWidth:/);
  r.height = lab(/Overall Height:/) || lab(/Max\.? Height:/) || lab(/\bHeight:/);
  r.length = lab(/Overall Length:/) || lab(/Max\.? Length:/) || lab(/(?<!(?:PU|Load|Unit|Trailer|Trlr\.)\s)\bLength:/);
  r.weight = num(/(?:Total )?Gross (?:Vehicle )?(?:Weight|Wt)[^:\n]*:\s*([\d,]{4,}(?:\s*lbs?\.?)?|LEGAL)/i) || num(/\bGVW:\s*([\d,]{4,})/i);
  switch (code) {
    case 'AR': r.permit_no = (g(/Permit ID\s*(\d+)/i) || [''])[0]; break;
    case 'CT': r.permit_no = (g(/Permit Number:\s*(\d+)/i) || [''])[0]; r.weight = num(/Max Permitted Weight:\s*([\d,]+)/i) || r.weight; break;
    case 'GA': r.permit_no = (g(/PERMIT #\s*([A-Z0-9]+)/) || [''])[0]; break;
    case 'IL': r.permit_no = (g(/Permit:\s*(R\d+)/) || [''])[0]; break;
    case 'IN': r.permit_no = (g(/Permit #\s*(\d{3} \d{4} \d{3})/) || [''])[0]; two('Effective From', 'Until'); break;
    case 'MA': {
      r.permit_no = (g(/Permit Number:\s*(\w+)/) || [''])[0]; two('Effective Date', 'Expiration Date');
      const d = grid([/^Overall Length:/, /^Overall Width:/, /^Overall Height:/], [-1, 1]); if (d) [r.length, r.width, r.height] = d.idx.map(k => clean(d.v[k]));
      for (let i = 1; i < L.length; i++) if (/^\s*Permitted Weight:/.test(L[i])) { const m = L[i - 1].match(/^\s*([\d,]{4,})/); if (m) r.weight = m[1] }
      break;
    }
    case 'MO': r.permit_no = (g(/Single Trip #\s*(\d+)/i) || g(/Permit #\s*(\d+)/) || [''])[0]; break;
    case 'NC': r.permit_no = (g(/Permit #\s*(S\w+)/) || [''])[0]; break;
    case 'NH': r.permit_no = (g(/Permit #:\s*(\d+)/) || [''])[0]; two('Effective Date', 'Expiration Date'); break;
    case 'OH': {
      r.permit_no = (g(/Permit Number:\s*(OH\d+)/) || [''])[0];
      const o = L.find(l => /^\s*Overall\s{3,}/.test(l)); if (o) { const c = cols(o); r.length = clean(c[1]); r.width = clean(c[2]); r.height = clean(c[3]) }
      break;
    }
    case 'PA': {
      r.permit_no = (g(/Permit # :\s*([\d-]+)/) || [''])[0];
      const m = t.match(/Total:\s+(\d+)\s+(\d+)\s+Total:\s+(\d+)\s+(\d+)\s+Total:\s+(\d+)\s+(\d+)/);
      if (m) { const f = (a, b) => `${+a}' ${+b}"`; r.length = f(m[1], m[2]); r.width = f(m[3], m[4]); r.height = f(m[5], m[6]) }
      break;
    }
    case 'SC': r.permit_no = (g(/PERMIT #:\s*(\w+)/) || [''])[0]; two('Valid From', 'To'); break;
    case 'TX': {
      r.permit_no = (g(/Permit Number:\s*(\d+)/) || [''])[0]; two('Effective', 'Expiration');
      const d = grid([/^Max\.? Width:/, /^Max Height:/, /^Max\.? Length:/], [-1, 1]); if (d) [r.width, r.height, r.length] = d.idx.map(k => clean(d.v[k]));
      for (let i = 1; i < L.length; i++) if (/Load Description:\s+Gross Weight:/.test(L[i])) { const m = L[i - 1].match(/([\d,]{4,}|LEGAL)\s*$/); if (m) r.weight = m[1] }
      break;
    }
  case 'CA':{r.permit_no=(g(/\b([a-z]\d{2}-\d{5,})\b/i)||[''])[0];two('\\bFROM:','\\bTO:');
   const m=t.match(/MAXIMUM HEIGHT:\s*(\S+\s*\S*")\s+MAXIMUM WIDTH:\s*(\S+\s*\S*")\s+MAXIMUM OVERALL LENGTH:\s*(\S+\s*\S*")/i);if(m){r.height=m[1];r.width=m[2];r.length=m[3]}
   r.weight=num(/GROSS NOT TO EXCEED\s*([\d,]{4,})/i)||r.weight;break}
  case 'IA':r.permit_no=(g(/Permit #\s*(\d+)/)||[''])[0];break;
  case 'MI':{r.permit_no=(g(/Permit No:\s*(\d+)/)||[''])[0];
   const e=t.match(/Effective Dates:\s*([\d\/,\s]+)/);if(e){const d=e[1].match(/\d{1,2}\/\d{1,2}\/\d{4}/g)||[];if(d.length){r.valid_from=d[0];r.valid_to=d[d.length-1]}}
   const o=L.find(l=>/^\s*Overall:\s{3,}/.test(l));if(o){const c=cols(o);r.width=clean(c[1]);r.height=clean(c[2]);r.length=clean(c[3]);r.weight=clean(c[4]||'')}break}
  case 'NE':{const i=L.findIndex(l=>/^\s*Permit No\.\s*$/.test(l));r.permit_no=i>0?((L[i-1].match(/(\d{6,})/)||[])[1]||''):(g(/Permit No\.\s*(\d+)/)||[''])[0];
   const k=L.findIndex(l=>/^\s*Valid Dates of Permits:/.test(l));const m=k>0&&L[k-1].match(new RegExp(P_DATE+String.raw`\s*-\s*`+P_DATE));if(m){r.valid_from=m[1];r.valid_to=m[2]}break}
  case 'NV':r.permit_no=(g(/Permit #:\s*(\d+)/)||[''])[0];two('Effective Date','until');break;
  case 'UT':{r.permit_no=(g(/\bNo\.\s*(\d{6,})/)||[''])[0];two('Starts','Expires');
   const i=L.findIndex(l=>/^\s*SIZE:.*Width\s+Length\s+Height/.test(l));if(i>=0){const v=cols(L[i+1]||'');if(v.length>=3){[r.width,r.length,r.height]=v.slice(-3).map(clean)}}
   r.weight=num(/Gross (?:Vehicle )?Weight:\s*([\d,]{4,})/i)||'';break}
  case 'WY':{const i=L.findIndex(l=>/Permit Number:\s*$/.test(l));r.permit_no=i>0?((L[i-1].match(/(\d{9,})/)||[])[1]||''):(g(/Permit Number:\s*(\d+)/)||[''])[0];
   two('Effective Date','Expiration Date');r.weight=num(/GVW:\s*([\d,]{4,}|LEGAL)/i)||r.weight;break}
  case 'OR':{r.permit_no=(g(/Permit #:\s*(OR[\d-]+)/)||[''])[0];two('Effective Date','until');
   const h=L.find(l=>/^\s*Height:.*Width:/.test(l));if(h){const v=h.match(new RegExp(P_VAL,'g'))||[];if(v.length>=5){r.height=clean(v[0]);r.width=clean(v[1]);r.length=clean(v[3])}}
   r.weight=num(/GVW:\s*([\d,]{4,})/i)||'';break}
    case 'WI': r.permit_no = (g(/Permit #\s*(SS\d+)/) || [''])[0]; break;
    case 'WV': {
      r.permit_no = (g(/Permit\s*#?:\s*(\d\d-\d{5,})/) || [''])[0];
      for (let i = 0; i < L.length; i++) if (/^\s*Start Date:\s+End Date:/.test(L[i])) { const m = (L[i + 1] || '').match(new RegExp(P_DATE + String.raw`\s+` + P_DATE)); if (m) { r.valid_from = m[1]; r.valid_to = m[2] } }
      const d = grid([/^Height:/, /^Width:/, /^Length:/], [1, 2, 3]); if (d) { [r.height, r.width, r.length] = d.idx.map(k => clean(d.v[k])); const w = d.v.filter(x => /lb/i.test(x)); if (w.length) r.weight = w[w.length - 1].replace(/\s*lb.*$/i, '') }
      break;
    }
  }
  if (!r.permit_no) r.permit_no = (g(/Permit\s*(?:Number|#|No\.?|ID)[:\s#]*([A-Z0-9-]{6,})/i) || g(/No\.\s*(\d{6,})/) || [''])[0];
  if (!r.valid_to) r.valid_to = (g(/(?:Expires?|Expiration|To|until)[:\s]*(\d{1,2}\/\d{1,2}\/\d{4})/i) || [''])[0];
  for (const k of ['width', 'height', 'length']) r[k] = clean(r[k]).replace(/^(\d+)-(\d\d)$/, (_, a, b) => `${+a}' ${+b}"`).replace(/(\d+)\s*ft\s*(\d+)\s*in/i, `$1' $2"`).replace(/'(\d)/, "' $1");
  r.weight = String(r.weight || '').replace(/\s+/g, ' ').trim();
  const ps = parseSteps(t, L); r.steps = ps.steps; r.mode = ps.mode; if (ps.total) r.total_miles = ps.total;
  return r;
}

export function parseSteps(t, L = t.split('\n')) {
  const steps = []; let total = 0;
  const roadOf = s => { const m = String(s).match(/\b(I|US|SR|IL|IN|NC|SC|GA|NH|MA|CT|OH|PA|TX|WI|WV|MO|AR|[A-Z]{2})[- ]?\d+[A-Z]?(?:\s+(?:N|S|E|W|NB|SB|EB|WB|BUS|ALT))?\b/); return m ? m[0] : '' };
  // ProMiles routing table: Miles | Route | To | Distance
  const re = /^\s*(<\s*0\.1|\d+\.\d+)\s{2,}(\S.*?)\s{2,}(\S.*?)\s{2,}(\d+\.\d+)(?:\s+\d{1,2}:\d\d(?::\d\d)?)?\s*$/;
  // the same table with Route first: Route | Miles | To | Distance (NH)
  const re2 = /^\s*([A-Za-z].*?)\s{2,}(\d+\.\d+)\s{2,}(\S.*?)\s{2,}(\d+\.\d+)(?:\s+\d{1,2}:\d\d(?::\d\d)?)?\s*$/;
  for (const l of L) {
    let m = l.match(re);
    if (m && !/^(Origin|Destination)\b/i.test(m[2])) { steps.push({ road: m[2].replace(/\s+(se|sw|ne|nw|n|s|e|w)$/i, ''), text: m[3], cum: parseFloat(m[4]) }); continue }
    m = l.match(re2); if (m && !/^(Origin|Destination|Final)/i.test(m[1])) steps.push({ road: m[1].replace(/\s+(se|sw|ne|nw|n|s|e|w)$/i, ''), text: m[3], cum: parseFloat(m[4]) });
  }
  if (steps.length) return { steps, total: steps[steps.length - 1].cum, mode: 'before' };
  // numbered directions with leg miles: "2. [state] Go on I-57 (163.1 miles)" (IL), "3. Keep left at the fork onto I-85 N (34.61 mi)" (NC)
  let cum = 0;
  for (const l of L) {
    const c = l.match(/^\s*[^\d\s].*\((\d+(?:\.\d+)?)\s*mi(?:les)?\)\s*$/); if (c && steps.length && !/^\s*\d{1,3}\.\s/.test(l)) { cum += parseFloat(c[1]); continue }
    const m = l.match(/^\s*(\d{1,3})\.\s+(?:\[[^\]]*\]\s*)?(.+?)\s*(?:\((\d+(?:\.\d+)?)\s*mi(?:les)?\))?\s*$/);
    if (!m || /^\d+\.\s+(Motor Carrier|Owner|NHDOT|Maximum|Pre-Trip|Did you)/i.test(l.trim())) continue;
    const n = +m[1]; if (n !== steps.length + 1) continue;
    const text = m[2].replace(/^Border Start:\s*(.+?)\s*-\s*(\S+)$/i, 'Start at the $1 state line on $2').replace(/^Border End:\s*(.+?)\s*-\s*(\S+)$/i, 'End at the $1 state line on $2');
    steps.push({ road: roadOf(text), text, cum: +cum.toFixed(2) }); if (m[3]) cum += parseFloat(m[3]);
  }
  const legs = L.filter(l => /^\s*.*\(\d+(?:\.\d+)?\s*mi(?:les)?\)\s*$/.test(l)).length;
  if (steps.length > 1 && legs >= steps.length / 2) { const tt = t.match(/Total (?:trip )?distance:\s*(\d+(?:\.\d+)?)/i); total = tt ? +tt[1] : +cum.toFixed(2); return { steps, total, mode: 'after' } }
  steps.length = 0;
  // SC: Origin [lat,lon] / Instruction | Miles / Destination [lat,lon]
  const o = t.match(/Origin:\s*(.+?)\s*\[(-?\d+\.\d+),\s*(-?\d+\.\d+)\]/), d = t.match(/Destination:\s*(.+?)\s*\[(-?\d+\.\d+),\s*(-?\d+\.\d+)\]/);
  if (o && d) {
    cum = 0; steps.push({ road: roadOf(o[1]), text: 'Start at ' + o[1], cum: 0, lat: +o[2], lon: +o[3] });
    const i0 = L.findIndex(l => /^\s*Instruction\s{2,}Miles/.test(l));
    for (let i = i0 + 1; i0 >= 0 && i < L.length && !/^\s*Destination:/.test(L[i]); i++) {
      const m = L[i].match(/^\s*(.+?)\s{2,}(\d+(?:\.\d+)?)\s*$/); if (!m) continue;
      if (steps.length > 1 || !/^Start on/i.test(m[1])) steps.push({ road: roadOf(m[1]), text: m[1].replace(/\s+([NSEW])\s+\1$/, ' $1'), cum: +cum.toFixed(2) }); cum += parseFloat(m[2]);
    }
    steps.push({ road: roadOf(d[1]), text: 'Arrive at ' + d[1], cum: +cum.toFixed(2), lat: +d[2], lon: +d[3] }); return { steps, total: +cum.toFixed(2), mode: 'after' };
  }
  return { steps: [], total: 0, mode: 'after' };
}

/** Caution step: local detour (same rule as the planner). */
export const isCaution = s => !!(s && (String(s.caution || '').trim() || /^(SH|SL|SS|FM|RM|LP|BI|BU|CR|Loop|Spur)\b|FR\b|WFR|NFR|SFR|EFR/i.test(String(s.road || '')) || /frontage|access road|\bloop\b|business|bridge|construction/i.test(String(s.text || ''))));
