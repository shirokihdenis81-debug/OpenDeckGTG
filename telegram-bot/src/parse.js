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

// The permit parser itself is the planner's code, shared file: /mnt/project-files/permits/parser/permitParse.js
// (copy it here as permitParse.cjs when it changes). Header fields for every state, route steps from tables and route lines.
import permitParse from './permitParse.cjs';
export const parsePermit = permitParse.parsePermit;

/** Caution step: local detour (same rule as the planner). */
export const isCaution = s => !!(s && (String(s.caution || '').trim() || /^(SH|SL|SS|FM|RM|LP|BI|BU|CR|Loop|Spur)\b|FR\b|WFR|NFR|SFR|EFR/i.test(String(s.road || '')) || /frontage|access road|\bloop\b|business|bridge|construction/i.test(String(s.text || ''))));
