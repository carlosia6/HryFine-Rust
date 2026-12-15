// Evaluador CDP minimo para QA de la WebView de HryFire.
// Uso: node tools/cdp_eval.mjs "expresion JS"
const list = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = list.find((p) => p.type === 'page');
if (!page) { console.error('no page'); process.exit(1); }
const ws = new WebSocket(page.webSocketDebuggerUrl);
let id = 0;
const pending = new Map();
const events = [];
ws.addEventListener('message', (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
  else if (m.method) events.push(m);
});
const send = (method, params = {}) => new Promise((resolve) => {
  const i = ++id;
  pending.set(i, resolve);
  ws.send(JSON.stringify({ id: i, method, params }));
});
await new Promise((r) => ws.addEventListener('open', r));
await send('Runtime.enable');
await send('Log.enable');
import fs from 'node:fs';
let expr = process.argv[2] || 'document.body.innerText.slice(0,4000)';
if (expr.startsWith('@')) expr = fs.readFileSync(expr.slice(1), 'utf8');
const res = await send('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true });
if (res.result && res.result.exceptionDetails) {
  console.log('EXCEPTION', JSON.stringify(res.result.exceptionDetails, null, 2));
} else if (res.error) {
  console.log('CDP_ERROR', JSON.stringify(res.error, null, 2));
} else {
  const v = res.result && res.result.result ? res.result.result.value : res.result;
  console.log(typeof v === 'string' ? v : JSON.stringify(v, null, 2));
}
const errs = events.filter((e) => e.method === 'Runtime.exceptionThrown' || (e.method === 'Log.entryAdded' && e.params.entry.level === 'error') || (e.method === 'Runtime.consoleAPICalled' && e.params.type === 'error'));
if (errs.length) console.log('EVENTS', JSON.stringify(errs.slice(0, 10), null, 2));
ws.close();
