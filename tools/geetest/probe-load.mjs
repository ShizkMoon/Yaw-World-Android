// Probe: does the bundled gt4-index.html bring up a GeeTest v4 challenge in desktop Chromium?
// Serves tools/geetest/assets over http://127.0.0.1 (file:// would give Origin: null) and reports
// what the page built, without dragging anything.
import fs from 'node:fs/promises';
import http from 'node:http';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ASSETS = path.join(HERE, 'assets');
const CAPTCHA_ID = '3b02ad39bd099fd3a8336d9347a189ab';

const TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.gif': 'image/gif' };

const server = http.createServer(async (req, res) => {
  const name = path.basename(new URL(req.url, 'http://127.0.0.1').pathname);
  try {
    const body = await fs.readFile(path.join(ASSETS, name));
    res.writeHead(200, { 'content-type': TYPES[path.extname(name)] || 'application/octet-stream' });
    res.end(body);
  } catch {
    res.writeHead(404).end('missing ' + name);
  }
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const port = server.address().port;

const task = await taskSpace('geetest gt4 probe');
const page = task.page('p1');
await page.cdp('Page.addScriptToEvaluateOnNewDocument', {
  source: `window.__gt4msgs = []; window.JSInterface = {
    gt4Notify: (s) => window.__gt4msgs.push(s),
    gt4AutoReport: (s) => window.__gt4msgs.push(s),
    call: (s) => window.__gt4msgs.push(s),
  };`,
});

const cfg = { captchaId: CAPTCHA_ID, product: 'bind', language: 'zh', timeout: 9000, loading: 'gt4-loading.gif' };
await page.goto(`http://127.0.0.1:${port}/gt4-index.html?x=${encodeURIComponent(JSON.stringify(cfg))}`);
await page.waitForFunction(() => !!window.captchaObj, null, { timeout: 20000 }).catch((e) => console.log('no captchaObj:', e.message));

const before = await page.evaluate(() => ({
  captcha: typeof window.captchaObj,
  methods: window.captchaObj ? Object.keys(window.captchaObj).slice(0, 40) : null,
  msgs: window.__gt4msgs.slice(0, 10),
  box: document.querySelector('[class*="geetest_box"]') ? document.querySelector('[class*="geetest_box"]').className : null,
}));
console.log('before show:', JSON.stringify(before));

const shown = await page.evaluate(() => {
  const c = window.captchaObj;
  if (!c) return 'no captchaObj';
  if (typeof c.showCaptcha === 'function') { c.showCaptcha(); return 'showCaptcha'; }
  if (typeof c.showBox === 'function') { c.showBox(); return 'showBox'; }
  return 'no show method';
});
console.log('show:', shown);

await page.waitForFunction(
  () => !!document.querySelector('[class*="geetest_slice"]'),
  null,
  { timeout: 15000 },
).then(() => console.log('slice present')).catch((e) => console.log('no slice:', e.message));

await page.waitForTimeout(1500);
const after = await page.evaluate(() => {
  const cls = (sel) => [...document.querySelectorAll(sel)].map((el) => {
    const r = el.getBoundingClientRect();
    return { cls: el.className, box: [r.x, r.y, r.width, r.height].map((v) => Math.round(v * 10) / 10) };
  });
  const bgEl = document.querySelector('[class*="geetest_bg"]');
  return {
    msgs: window.__gt4msgs.slice(0, 12),
    innerWidth: window.innerWidth,
    dpr: window.devicePixelRatio,
    nodes: {
      bg: cls('[class*="geetest_bg"]'),
      slice: cls('[class*="geetest_slice"]'),
      btn: cls('[class*="geetest_btn"]'),
    },
    bgImage: bgEl ? getComputedStyle(bgEl).backgroundImage.slice(0, 120) : null,
  };
});
console.log('after show:', JSON.stringify(after, null, 1));
await page.screenshot({ path: path.join(HERE, 'out', 'probe-load.png') });
console.log('shot:', path.join(HERE, 'out', 'probe-load.png'));

server.close();
await task.finish({ keep: [] });
