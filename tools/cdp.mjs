// Pequeño cliente CDP para la WebView de depuración de HryFire.
// Uso: node tools/cdp.mjs eval "document.body.innerText"
//      node tools/cdp.mjs shot tools/shot.png
import fs from 'node:fs';

const [, , action, ...rest] = process.argv;
const targets = await (await fetch('http://127.0.0.1:9222/json')).json();
const page = targets.find((t) => t.type === 'page') || targets[0];
if (!page) { console.error('sin target'); process.exit(1); }
const ws = new WebSocket(page.webSocketDebuggerUrl);
let nextId = 1;
const pending = new Map();
function send(method, params = {}) {
  return new Promise((resolve, reject) => {
    const id = nextId++;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
}
ws.addEventListener('message', (ev) => {
  const msg = JSON.parse(ev.data);
  if (msg.id && pending.has(msg.id)) {
    const p = pending.get(msg.id); pending.delete(msg.id);
    if (msg.error) p.reject(new Error(JSON.stringify(msg.error))); else p.resolve(msg.result);
  }
});
await new Promise((resolve, reject) => {
  ws.addEventListener('open', resolve);
  ws.addEventListener('error', (e) => reject(new Error('ws error')));
});
try {
  if (action === 'eval') {
    const expression = rest.join(' ');
    const res = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true, userGesture: true });
    if (res.exceptionDetails) {
      console.error('EXCEPTION', JSON.stringify(res.exceptionDetails.exception || res.exceptionDetails));
      process.exitCode = 1;
    } else {
      const v = res.result && res.result.value;
      console.log(typeof v === 'string' ? v : JSON.stringify(v, null, 2));
    }
  } else if (action === 'shot') {
    const out = rest[0] || 'shot.png';
    const res = await send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(out, Buffer.from(res.data, 'base64'));
    console.log(out);
  } else {
    console.error('acción desconocida'); process.exitCode = 1;
  }
} finally {
  ws.close();
}
