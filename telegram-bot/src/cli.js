// For testing on a computer: node src/cli.js permit.pdf [out.osl.json]
// Prints the points and the Google Maps links; uses ./maps-cache for the state maps.
import fs from 'fs';
import { processPermit } from './permit.js';

const [file, out] = process.argv.slice(2);
if (!file) { console.log('usage: node src/cli.js permit.pdf [out.osl.json]'); process.exit(1) }
const r = await processPermit(fs.readFileSync(file), { mapsDir: 'maps-cache', apiKey: process.env.ANTHROPIC_API_KEY || '' });
console.log(r.info.state, r.info.permit_no, '·', r.osl.steps.length, 'points ·', r.source);
for (const s of r.osl.steps) console.log(String(s.cum ?? '').padStart(7), (s.road || '').slice(0, 18).padEnd(18), s.lat, s.lon, s.text);
for (const n of r.notes) console.log('note:', n);
for (const l of r.links) console.log(l);
if (out) fs.writeFileSync(out, JSON.stringify(r.osl));
