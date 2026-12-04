/**
 * Modo de prueba local: chatea con el bot para probar FAQs, reservas y encuestas.
 *
 * - Envía tus mensajes al webhook del backend como si fueran de un cliente.
 * - Muestra lo que el bot guardó en la base (incluidas las encuestas numeradas).
 * - Solo acepta números de prueba que empiezan por 999: no son números de WhatsApp,
 *   así que nunca le llega nada a una persona real.
 *
 * Uso: node scripts/test-chat.js  →  http://localhost:3010
 */
const http = require('http');
const { execFile } = require('child_process');

const PORT = Number(process.env.TEST_CHAT_PORT || 3010);
const WEBHOOK = process.env.BACKEND_WEBHOOK_URL || 'http://localhost:8080/api/webhook/message';
const SECRET = process.env.WA_WEBHOOK_SECRET || 'devsecret';
const PHONE_OK = /^999\d{6}$/;

function psql(sql) {
  return new Promise((resolve, reject) => {
    execFile('docker', ['exec', 'wamvp_postgres', 'psql', '-U', 'wamvp_user', '-d', 'whatsapp_mvp', '-tAc', sql],
      (err, stdout, stderr) => (err ? reject(new Error(stderr || err.message)) : resolve(stdout.trim())));
  });
}

function readBody(req) {
  return new Promise((resolve) => {
    let data = '';
    req.on('data', (c) => (data += c));
    req.on('end', () => {
      try { resolve(JSON.parse(data || '{}')); } catch (e) { resolve({}); }
    });
  });
}

function send(res, status, body, type = 'application/json') {
  res.writeHead(status, { 'Content-Type': type });
  res.end(typeof body === 'string' ? body : JSON.stringify(body));
}

async function forward(phone, text) {
  const body = {
    waMessageId: `TEST${Date.now()}${Math.floor(Math.random() * 1e6)}`,
    phone,
    remoteJid: `${phone}@lid`,
    displayName: 'Cliente Prueba',
    content: text,
    messageType: 'TEXT',
    timestamp: new Date().toISOString(),
  };
  const res = await fetch(WEBHOOK, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Webhook-Secret': SECRET },
    body: JSON.stringify(body),
  });
  if (!res.ok) throw new Error(`webhook ${res.status}`);
}

async function history(phone) {
  const out = await psql(
    "select m.direction || '|' || to_char(m.sent_at, 'HH24:MI:SS') || '|' || replace(encode(convert_to(m.content, 'UTF8'), 'base64'), E'\\n', '') " +
    'from messages m join conversations c on c.id = m.conversation_id ' +
    `join contacts k on k.id = c.contact_id where k.phone = '${phone}' order by m.sent_at, m.id`);
  if (!out) return [];
  return out.split('\n').map((line) => {
    const [direction, time, b64] = line.split('|');
    return { direction, time, text: Buffer.from(b64 || '', 'base64').toString('utf8') };
  });
}

async function reset(phone) {
  await psql(
    'begin; ' +
    `create temp table tp as select id from contacts where phone = '${phone}'; ` +
    'delete from reservation_drafts where conversation_id in (select c.id from conversations c where c.contact_id in (select id from tp)); ' +
    'delete from reservations where phone_number in (select phone from contacts where id in (select id from tp)); ' +
    'delete from messages where conversation_id in (select c.id from conversations c where c.contact_id in (select id from tp)); ' +
    'delete from conversations where contact_id in (select id from tp); ' +
    'delete from contacts where id in (select id from tp); commit;');
}

const PAGE = `<!doctype html><html lang="es"><head><meta charset="utf-8"><title>Prueba del bot</title>
<style>
body{font-family:system-ui,sans-serif;margin:0;background:#e5ddd5;height:100vh;display:flex;flex-direction:column}
header{background:#075e54;color:#fff;padding:10px 14px;display:flex;gap:10px;align-items:center;flex-wrap:wrap}
header input{padding:6px;border-radius:6px;border:0;width:130px}
header button{padding:6px 10px;border:0;border-radius:6px;cursor:pointer}
#chat{flex:1;overflow-y:auto;padding:14px;display:flex;flex-direction:column;gap:8px}
.m{max-width:75%;padding:8px 10px;border-radius:8px;white-space:pre-wrap;box-shadow:0 1px 1px #0002}
.IN{align-self:flex-end;background:#dcf8c6}.OUT{align-self:flex-start;background:#fff}
.t{font-size:11px;color:#667;margin-top:4px;text-align:right}
footer{display:flex;gap:8px;padding:10px;background:#f0f0f0}
footer textarea{flex:1;padding:8px;border-radius:8px;border:1px solid #ccc;resize:none;height:44px}
footer button{padding:0 18px;border:0;border-radius:8px;background:#075e54;color:#fff;cursor:pointer}
.warn{color:#ffd;font-size:12px}
</style></head><body>
<header><strong>Modo prueba</strong>
<label>Teléfono de prueba <input id="phone" value="999000001"></label>
<button onclick="newPhone()">Nuevo cliente</button>
<button onclick="resetChat()">Borrar chat</button>
<span class="warn">Solo números 999XXXXXX (no llegan a WhatsApp real)</span></header>
<div id="chat"></div>
<footer><textarea id="txt" placeholder="Escribe como cliente (Ctrl/Cmd+Enter)"></textarea><button onclick="sendMsg()">Enviar</button></footer>
<script>
const chat=document.getElementById('chat'),txt=document.getElementById('txt'),phoneEl=document.getElementById('phone');
function esc(s){return s.replace(/[&<>]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;'}[c]));}
async function load(){
  const r=await fetch('/api/history?phone='+phoneEl.value);
  const j=await r.json();
  chat.innerHTML=j.messages.map(m=>'<div class="m '+m.direction+'">'+esc(m.text)+'<div class="t">'+m.time+'</div></div>').join('');
  chat.scrollTop=chat.scrollHeight;
}
async function sendMsg(){
  const text=txt.value.trim(); if(!text) return;
  txt.value='';
  const r=await fetch('/api/send',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({phone:phoneEl.value,text})});
  if(!r.ok){alert(await r.text());return;}
  await waitAndLoad();
}
async function waitAndLoad(){ for(let i=0;i<4;i++){ await new Promise(r=>setTimeout(r,1200)); await load(); } }
async function resetChat(){ if(!confirm('¿Borrar el chat y las reservas de este número de prueba?')) return; await fetch('/api/reset',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({phone:phoneEl.value})}); await load(); }
function newPhone(){ phoneEl.value='999'+String(Math.floor(Math.random()*1e6)).padStart(6,'0'); load(); }
txt.addEventListener('keydown',e=>{if(e.key==='Enter'&&(e.metaKey||e.ctrlKey)){e.preventDefault();sendMsg();}});
phoneEl.addEventListener('change',load);
load();
</script></body></html>`;

http.createServer(async (req, res) => {
  const url = new URL(req.url, `http://localhost:${PORT}`);
  try {
    if (req.method === 'GET' && url.pathname === '/') return send(res, 200, PAGE, 'text/html; charset=utf-8');

    const phone = url.searchParams.get('phone') || '';
    if (req.method === 'GET' && url.pathname === '/api/history') {
      if (!PHONE_OK.test(phone)) return send(res, 400, { error: 'Usa un número 999XXXXXX' });
      return send(res, 200, { messages: await history(phone) });
    }

    if (req.method === 'POST' && url.pathname === '/api/send') {
      const body = await readBody(req);
      if (!PHONE_OK.test(body.phone || '')) return send(res, 400, 'Usa un número 999XXXXXX');
      if (!body.text) return send(res, 400, 'Mensaje vacío');
      await forward(body.phone, body.text);
      return send(res, 200, { ok: true });
    }

    if (req.method === 'POST' && url.pathname === '/api/reset') {
      const body = await readBody(req);
      if (!PHONE_OK.test(body.phone || '')) return send(res, 400, 'Usa un número 999XXXXXX');
      await reset(body.phone);
      return send(res, 200, { ok: true });
    }

    send(res, 404, { error: 'not found' });
  } catch (err) {
    send(res, 500, { error: err.message });
  }
}).listen(PORT, () => console.log(`🧪 Modo prueba del bot en http://localhost:${PORT}`));
