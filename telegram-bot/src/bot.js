// OSL permit bot for Telegram: send it a permit PDF, it answers with the .osl route file for the
// OpenDeckGTG / OSL Map app and a Google Maps link. Runs on the user's own computer (long polling, no server).
import fs from 'fs';
import path from 'path';
import os from 'os';
import readline from 'readline';
import { processPermit, UserError } from './permit.js';

const VERSION = '1.0.0';
const compiled = !/^(node|bun)(\.exe)?$/i.test(path.basename(process.execPath));
import { fileURLToPath } from 'url';
const SCRIPT = compiled ? process.execPath : fileURLToPath(import.meta.url);
// the bot's folder: next to the .exe, next to the one-file bot.mjs, or the project folder (src/bot.js)
const HOME = compiled ? path.dirname(process.execPath) : (path.basename(path.dirname(SCRIPT)) === 'src' ? path.resolve(path.dirname(SCRIPT), '..') : path.dirname(SCRIPT));
const CONFIG = path.join(HOME, 'config.json');
const MAPS = path.join(HOME, 'maps-cache');
const LOG = path.join(HOME, 'bot.log');

const log = (...a) => {
  const line = new Date().toISOString().slice(0, 19).replace('T', ' ') + ' ' + a.join(' ');
  console.log(line);
  try { fs.appendFileSync(LOG, line + '\n') } catch {}
};

function loadConfig() { try { return JSON.parse(fs.readFileSync(CONFIG, 'utf8')) } catch { return {} } }
function saveConfig(c) { fs.writeFileSync(CONFIG, JSON.stringify(c, null, 2)) }

let rl = null, pending = null, inputClosed = false;
const ask = q => new Promise(res => {
  if (inputClosed) { console.log(q); return res('') }
  if (!rl) { rl = readline.createInterface({ input: process.stdin, output: process.stdout }); rl.on('close', () => { rl = null; inputClosed = true; if (pending) { const p = pending; pending = null; p('') } }) }
  pending = res;
  try { rl.question(q, a => { pending = null; res(a.trim()) }) } catch { pending = null; res('') }
});
const doneAsking = () => { if (rl) { const r = rl; rl = null; r.close(); inputClosed = false } };

// ---------- Telegram ----------
let TOKEN = '';
const API = process.env.OSL_TG_API || 'https://api.telegram.org';   // override only for tests
async function tg(method, body, isForm = false) {
  const r = await fetch(`${API}/bot${TOKEN}/${method}`, isForm ? { method: 'POST', body } : { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body || {}) });
  const j = await r.json().catch(() => ({ ok: false, description: 'HTTP ' + r.status }));
  if (!j.ok) throw new Error(method + ': ' + j.description);
  return j.result;
}
const send = (chat, text, extra = {}) => tg('sendMessage', { chat_id: chat, text, parse_mode: 'HTML', disable_web_page_preview: true, ...extra });
const esc = s => String(s ?? '').replace(/[&<>]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[c]));

async function sendFile(chat, name, data, caption) {
  const f = new FormData();
  f.append('chat_id', String(chat));
  f.append('document', new Blob([data], { type: 'application/json' }), name);
  if (caption) { f.append('caption', caption); f.append('parse_mode', 'HTML') }
  return tg('sendDocument', f, true);
}

// ---------- setup on first start ----------
async function setup(cfg) {
  console.log('\n=== OSL бот для пермитов, версия ' + VERSION + ' ===\n');
  while (!cfg.token) {
    const t = await ask('Вставь токен бота от @BotFather (правый клик в этом окне = вставить) и нажми Enter:\n> ');
    TOKEN = t;
    try { const me = await tg('getMe'); cfg.token = t; cfg.bot_name = me.username; console.log('Бот найден: @' + me.username + '\n') }
    catch (e) { console.log('Telegram не принял этот токен (' + e.message + '). Попробуй ещё раз.\n') }
  }
  if (cfg.claude_key === undefined) {
    const k = await ask('Ключ Claude API не обязателен (начинается с sk-ant-): он только уточняет маршруты, записанные одной строкой.\nЕсли ключа нет, просто нажми Enter:\n> ');
    cfg.claude_key = k.startsWith('sk-ant-') ? k : '';
  }
  if (process.platform === 'win32' && cfg.autostart === undefined) {
    const a = await ask('Запускать бота сам при включении компьютера? (Д/н): ');
    cfg.autostart = !/^[нn]/i.test(a);
    if (cfg.autostart) {
      try {
        const dir = path.join(process.env.APPDATA || path.join(os.homedir(), 'AppData', 'Roaming'), 'Microsoft', 'Windows', 'Start Menu', 'Programs', 'Startup');
        fs.writeFileSync(path.join(dir, 'OSL-Bot.bat'), `@echo off\r\ncd /d "${HOME}"\r\nstart "OSL bot" /min ${compiled ? `"${process.execPath}"` : `"${process.execPath}" "${SCRIPT}"`}\r\n`);
        console.log('Готово: бот будет запускаться сам.\n');
      } catch (e) { console.log('Не получилось добавить в автозапуск: ' + e.message + '\n') }
    }
  }
  saveConfig(cfg);
  doneAsking();
}

// keep Windows from sleeping while the bot runs (the screen may still turn off)
async function keepAwake() {
  if (process.platform !== 'win32' || typeof Bun === 'undefined') return;
  try {
    const { dlopen, FFIType } = await import('bun:ffi');
    const k = dlopen('kernel32.dll', { SetThreadExecutionState: { args: [FFIType.u32], returns: FFIType.u32 } });
    k.symbols.SetThreadExecutionState(0x80000000 | 0x00000001);   // ES_CONTINUOUS | ES_SYSTEM_REQUIRED
  } catch (e) { log('keep-awake failed:', e.message) }
}

// ---------- messages ----------
const HELP = `Пришли мне PDF пермита, я отвечу:
• файлом <b>.osl</b> для приложения OpenDeckGTG (вкладка PermitNavi → открыть файл .osl);
• ссылкой на маршрут в <b>Google Maps</b>.

Штаты (23): AR, CA, CT, GA, IA, IL, IN, MA, MI, MO, NC, NE, NH, NV, OH, OR, PA, SC, TX, UT, WI, WV, WY. Ключ Claude API не нужен; там, где маршрут записан одной строкой (AR, CA, CT, IA, MI, MO, NE, UT, WI), точки ставятся по названиям дорог%CLAUDE%. Адреса начала и финиша бот находит сам (бесплатный поиск адресов US Census).
Точки маршрута ставятся по картам дорог штата и милям из пермита. Всегда сверяйся с самим пермитом.

/invite — пригласить ещё одного человека (только для хозяина бота)`;

function summary(i, source) {
  const row = (k, v) => v ? `${k}: <b>${esc(v)}</b>\n` : '';
  return `<b>${esc(i.state)} · пермит ${esc(i.permit_no || '—')}</b>\n` + row('Действует', [i.valid_from, i.valid_to].filter(Boolean).join(' – ')) +
    row('Ширина', i.width) + row('Высота', i.height) + row('Длина', i.length) + row('Вес', i.weight) + row('Миль', i.total_miles) +
    (source === 'claude' ? 'Маршрут прочитан с помощью Claude.\n' : '');
}

let busy = Promise.resolve();
async function onDocument(cfg, msg) {
  const chat = msg.chat.id, doc = msg.document;
  if (!/pdf$/i.test(doc.mime_type || '') && !/\.pdf$/i.test(doc.file_name || '')) return send(chat, 'Нужен PDF файл пермита.');
  if (doc.file_size > 20e6) return send(chat, 'Файл больше 20 МБ, Telegram не даёт боту его скачать.');
  const wait = await send(chat, '⏳ Читаю пермит и ставлю маршрут на карту… Обычно до минуты.');
  busy = busy.then(async () => {
    try {
      const f = await tg('getFile', { file_id: doc.file_id });
      const r = await fetch(`${API}/file/bot${TOKEN}/${f.file_path}`);
      const buf = Buffer.from(await r.arrayBuffer());
      const t0 = Date.now();
      const res = await processPermit(buf, { mapsDir: MAPS, apiKey: cfg.claude_key, log: s => log('  step', s) });
      log('permit', doc.file_name, res.info.state_code, res.info.permit_no, res.osl.steps.length, 'points', Date.now() - t0, 'ms');
      const name = `${String(res.info.permit_no || 'permit').replace(/[^A-Za-z0-9-]/g, '') || 'permit'}_${res.info.state_code}.osl.json`;
      await sendFile(chat, name, JSON.stringify(res.osl), summary(res.info, res.source) + `Точек маршрута: <b>${res.osl.steps.length}</b>`);
      const kb = res.links.map((u, k) => [{ text: res.links.length > 1 ? `🗺 Google Maps, часть ${k + 1} из ${res.links.length}` : '🗺 Открыть в Google Maps', url: u }]);
      let text = res.links.length > 1 ? `Маршрут длинный, Google Maps берёт до 10 точек за раз, поэтому он разбит на ${res.links.length} части. Каждая следующая начинается там, где кончилась предыдущая.` : 'Маршрут в Google Maps:';
      if (res.notes.length) text += '\n\n⚠️ ' + res.notes.map(esc).join('\n⚠️ ');
      await send(chat, text, kb.length ? { reply_markup: { inline_keyboard: kb } } : {});
    } catch (e) {
      log('error', doc.file_name, e.stack || e.message);
      await send(chat, e instanceof UserError ? '❌ ' + esc(e.message) : '❌ Не получилось разобрать этот PDF: ' + esc(e.message));
    } finally { tg('deleteMessage', { chat_id: chat, message_id: wait.message_id }).catch(() => {}) }
  });
  return busy;
}

async function onMessage(cfg, msg) {
  const chat = msg.chat.id, uid = msg.from?.id, text = (msg.text || '').trim();
  cfg.users ||= [];
  // the first person to write becomes the owner; others join with an invite code
  if (!cfg.owner) { cfg.owner = uid; cfg.users.push(uid); saveConfig(cfg); log('owner set', uid, msg.from?.username || '') }
  if (!cfg.users.includes(uid)) {
    const m = text.match(/^\/(?:join|start)\s+(\S+)/);
    if (m && cfg.invite && m[1] === cfg.invite) { cfg.users.push(uid); cfg.invite = ''; saveConfig(cfg); return send(chat, 'Готово, доступ открыт.\n\n' + HELP.replace('%CLAUDE%', cfg.claude_key ? ' и уточняются через Claude' : '')) }
    return send(chat, 'Это личный бот. Попроси у хозяина код приглашения и пришли: /join КОД');
  }
  if (msg.document) return onDocument(cfg, msg);
  if (/^\/invite/.test(text)) {
    if (uid !== cfg.owner) return send(chat, 'Приглашать может только хозяин бота.');
    cfg.invite = Math.random().toString(36).slice(2, 8).toUpperCase(); saveConfig(cfg);
    return send(chat, `Перешли это человеку:\n\nОткрой @${esc(cfg.bot_name || 'бота')} и отправь <code>/join ${cfg.invite}</code>\n\nКод одноразовый.`);
  }
  return send(chat, HELP.replace('%CLAUDE%', cfg.claude_key ? ' и уточняются через Claude' : ''));
}

async function main() {
  // Russian text in the old Windows console
  if (process.platform === 'win32') { try { (await import('child_process')).execSync('chcp 65001', { stdio: 'ignore' }) } catch {} }
  const cfg = loadConfig();
  if (!cfg.token || cfg.claude_key === undefined) await setup(cfg);
  TOKEN = cfg.token;
  await keepAwake();
  try { await tg('deleteWebhook', {}) } catch {}
  log(`OSL бот ${VERSION} запущен: @${cfg.bot_name || '?'}. Не закрывай это окно, пока бот нужен.`);
  if (!cfg.owner) log('Открой бота в Telegram и отправь ему /start: первый, кто напишет, станет хозяином бота.');
  let offset = 0, fails = 0;
  for (;;) {
    try {
      const ups = await tg('getUpdates', { offset, timeout: 50, allowed_updates: ['message'] });
      fails = 0;
      for (const u of ups) {
        offset = u.update_id + 1;
        if (u.message) onMessage(cfg, u.message).catch(e => log('error', e.message));
      }
    } catch (e) {
      fails++;
      if (/Unauthorized|401/.test(e.message)) { log('Telegram не принимает токен. Удали config.json и запусти бота заново.'); await ask('Нажми Enter, чтобы закрыть.'); process.exit(1) }
      if (fails === 1 || fails % 20 === 0) log('нет связи с Telegram, пробую снова:', e.message);
      await new Promise(r => setTimeout(r, Math.min(30000, 2000 * fails)));
    }
  }
}

main().catch(async e => { log('fatal', e.stack || e.message); await ask('Ошибка. Нажми Enter, чтобы закрыть.'); process.exit(1) });
