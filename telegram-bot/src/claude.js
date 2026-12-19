// Optional: Claude reads permits whose route is only a text line (AR, CT, MO, PA, WI) and places the points.
// Same prompt as the OSL Map planner. Needs the user's Claude API key (config.json).
import Anthropic from '@anthropic-ai/sdk';

export async function claudeRoute(apiKey, pdfText) {
  const client = new Anthropic({ apiKey });
  const prompt = `You are reading a US oversize/overweight transport permit. Return ONLY JSON, no explanations, in this schema:
{"state":"state name in English","state_code":"two-letter US postal code, e.g. CO","permit_no":"","valid_from":"MM/DD/YYYY","valid_to":"MM/DD/YYYY","width":"","height":"","length":"overall length as written, e.g. 75' or LEGAL","weight":"gross weight as written, e.g. 80,000 lbs or LEGAL","total_miles":number,
"rules":["up to 8 short rules written in English: travel hours, weather/wind, curfews, lights, signs, escorts"],
"steps":[{"road":"I-25","text":"short driving instruction in ENGLISH for voice navigation, with the exit number, e.g. Take Exit 217B to I-270 East","caution":"short English note if this step is part of a local detour (loop, frontage or access road, business route, state or farm road around a bridge, construction or city streets), otherwise empty","cum":cumulative_miles,"lat":number,"lon":number}]}
steps: in order from start to finish; the first step is the start (state line or address), the last is the finish.
IMPORTANT: a step is ONE point where the driver changes from one road to another (an interchange, exit or intersection). Many permits list EXIT and RAMP as separate rows: merge them with the road they lead to into ONE step. A city or place after "toward" is only the sign direction: put it inside the text of the same step, never as its own step. "road" is the road the driver is ON before the maneuver. When the permit prints coordinates, use them exactly. lat/lon is the maneuver point (interchange, exit, intersection), as precise as you can from your knowledge. If the permit has no table, rebuild the steps from the route line (Route/Via/Routing).
Permit text:
"""${pdfText.slice(0, 18000)}"""`;
  const res = await client.beta.messages.create({
    model: 'claude-opus-5-5',
    max_tokens: 16000,
    betas: ['server-side-fallback-2026-07-01'],
    fallbacks: 'default',
    output_config: { effort: 'medium' },
    messages: [{ role: 'user', content: prompt }],
  });
  if (res.stop_reason === 'refusal') throw new Error('Claude declined the request');
  const text = res.content.filter(b => b.type === 'text').map(b => b.text).join('');
  const m = text.match(/\{[\s\S]*\}/);
  if (!m) throw new Error('Claude returned no JSON');
  const v = JSON.parse(m[0]);
  if (!Array.isArray(v.steps) || !v.steps.length) throw new Error('Claude found no route');
  return v;
}
