// GeeTest v4 slider solve for the runner's login flow, driven by ego-browser.
//
// `runner login` stops with exit code 2 when `checkGeeUse` answers `data:false` and writes the
// attempt to runner/state/login-attempt.json. That attempt carries the uuid the slider result has
// to be bound to. This script loads the app's own `gt4-index.html` + `gt4.js` (extracted from
// apk/base.apk, GeeTest SDK 1.9.9) in a real Chromium page, shows the challenge, locates the notch
// with the page-side algorithm from `.agents/knowledge/geetest-automation.md` §3, drags the slider with real
// pointer input, and writes the SDK's `getValidate()` output to runner/state/geetest-result.json.
//
// Why a real page and a real mouse: the SDK drops untrusted events, and the notch is only
// measurable from the challenge images the page itself loaded. There is no shortcut.
//
// Run it through the wrapper (ego-browser owns the Node runtime):
//   tools/geetest/solve.sh
// Optional inputs: tools/geetest/solve-args.json {uuid, captchaId, attempts, minScore}
// Output: runner/state/geetest-result.json, consumed by `runner login --gee <file>`.

import { appendFileSync } from 'node:fs';
import fs from 'node:fs/promises';
import http from 'node:http';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, '..', '..');
const ASSETS = path.join(HERE, 'assets');
const OUT_DIR = path.join(HERE, 'out');
const ATTEMPT_FILE = path.join(REPO, 'runner', 'state', 'login-attempt.json');
const RESULT_FILE = path.join(REPO, 'runner', 'state', 'geetest-result.json');
const ARGS_FILE = path.join(HERE, 'solve-args.json');
const AUTOSOLVE = path.join(REPO, 'client', 'app', 'src', 'main', 'assets', 'gt4-autosolve.js');
const LOG_FILE = path.join(OUT_DIR, 'solve.log');
const DEFAULT_CAPTCHA_ID = '3b02ad39bd099fd3a8336d9347a189ab';
const TOLERANCE_CSS = 2.5;

const log = (...parts) => {
  const line = parts
    .map((part) => (typeof part === 'string' ? part : JSON.stringify(part)))
    .join(' ');
  appendFileSync(LOG_FILE, line + '\n');
  console.log(line);
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const round1 = (v) => (typeof v === 'number' ? Math.round(v * 10) / 10 : v);

async function readJson(file) {
  try {
    return JSON.parse(await fs.readFile(file, 'utf8'));
  } catch {
    return null;
  }
}

const args = (await readJson(ARGS_FILE)) || {};
const attempt = (await readJson(ATTEMPT_FILE)) || {};
const uuid = args.uuid || attempt.uuid || null;
if (!uuid) {
  log('FAIL no uuid: run `runner/run.sh login` first so it writes ' + ATTEMPT_FILE
    + ', or set uuid in ' + ARGS_FILE);
  process.exit(2);
}
if (attempt.uuid && attempt.uuid !== uuid) {
  log('warn: solving for uuid=' + uuid + ' but the pending attempt is ' + attempt.uuid
    + ' (geevalidate binds to the uuid in the attempt file)');
}
const captchaId = args.captchaId || attempt.captchaId || DEFAULT_CAPTCHA_ID;
const attempts = Math.max(1, Number(args.attempts) || 4);
// The notch correlation's own confidence: every challenge that solved scored ≥67, and the misses
// that the measurement can be blamed for sat at 50-61. A weak match reloads instead of spending a
// drag on a wrong candidate.
const minScore = Number(args.minScore) || 42;
const settleTimeoutMs = Number(args.settleTimeoutMs) || 15000;
const dragTimeoutMs = Number(args.dragTimeoutMs) || 9000;
const resultTimeoutMs = Number(args.resultTimeoutMs) || 9000;

const runStamp = new Date().toISOString().replace(/[:.]/g, '-').slice(5, 19);
await fs.mkdir(OUT_DIR, { recursive: true });
await fs.writeFile(LOG_FILE, '');
log('solve uuid=' + uuid + ' captchaId=' + captchaId + ' attempts=' + attempts);

// ---------------------------------------------------------------------------------------------
// Static server: gt4.js fetches the challenge from static.geetest.com and reads its own images
// back through a canvas, so the page needs an http origin with CORS, not file:// (Origin: null).
// ---------------------------------------------------------------------------------------------
const CONTENT_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.gif': 'image/gif',
};
const server = http.createServer(async (req, res) => {
  const name = path.basename(new URL(req.url, 'http://127.0.0.1').pathname);
  try {
    const body = await fs.readFile(path.join(ASSETS, name));
    res.writeHead(200, { 'content-type': CONTENT_TYPES[path.extname(name)] || 'application/octet-stream' });
    res.end(body);
  } catch {
    res.writeHead(404).end('missing ' + name);
  }
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const port = server.address().port;
const pageUrl = `http://127.0.0.1:${port}/gt4-index.html?x=${encodeURIComponent(JSON.stringify({
  captchaId,
  product: 'bind',
  language: 'zh',
  timeout: 9000,
  loading: 'gt4-loading.gif',
}))}`;

// Runs before any page script on every document. The page reports through `JSInterface`; the stub
// keeps gt4-index's bridge calls (ready/result/fail/error) instead of dropping them on a missing
// native object, and `__gt4bootAt` is how a stale document is detected between attempts.
const INIT_SCRIPT = `
window.__gt4msgs = [];
window.__gt4bootAt = Date.now();
window.__gt4reports = [];
window.JSInterface = {
  gt4Notify: function (s) { window.__gt4msgs.push(s); },
  gt4AutoReport: function (s) { window.__gt4reports.push(s); },
  call: function (s) { window.__gt4msgs.push(s); },
};
window.__gt4host = {
  sliceEl: function () {
    var all = document.querySelectorAll('[class*="geetest_slice"]');
    for (var i = 0; i < all.length; i++) {
      var c = ' ' + all[i].className + ' ';
      if (c.indexOf('geetest_slice_bg') === -1 && c.indexOf('geetest_slice_animate') === -1) {
        return all[i];
      }
    }
    return null;
  },
  sliceLeft: function () {
    var el = this.sliceEl();
    return el ? el.getBoundingClientRect().x : null;
  },
  validate: function () {
    try {
      return window.captchaObj && window.captchaObj.getValidate
        ? window.captchaObj.getValidate()
        : null;
    } catch (e) {
      return null;
    }
  },
};
`;

// ---------------------------------------------------------------------------------------------
// Page driving
// ---------------------------------------------------------------------------------------------
const task = await taskSpace('geetest gt4 solve');
const page = task.page('p1');
await page.cdp('Page.addScriptToEvaluateOnNewDocument', { source: INIT_SCRIPT });

const autosolveSource = await fs.readFile(AUTOSOLVE, 'utf8');

async function openChallenge(first) {
  const previousBoot = first ? 0 : await page.evaluate(() => window.__gt4bootAt || 0);
  if (first) {
    await page.goto(pageUrl, { timeout: 45000 });
  } else {
    // `goto` to the URL the page already shows can be served as a no-op; reload always builds a
    // new document, which is the only way to get a new challenge.
    await page.reload({ timeout: 45000 });
  }
  await page.waitForFunction(
    (previous) => (window.__gt4bootAt || 0) > previous,
    previousBoot,
    { timeout: 30000 },
  );
  await page.waitForFunction(() => !!window.captchaObj, null, { timeout: 30000 });
  const shown = await page.evaluate(() => {
    const c = window.captchaObj;
    if (typeof c.showCaptcha === 'function') {
      c.showCaptcha();
      return 'showCaptcha';
    }
    if (typeof c.showBox === 'function') {
      c.showBox();
      return 'showBox';
    }
    return 'none';
  });
  if (shown === 'none') {
    throw new Error('captchaObj has neither showCaptcha nor showBox');
  }
  await page.waitForFunction(
    () => !!window.__gt4host.sliceEl(),
    null,
    { timeout: 20000 },
  );
  await page.evaluate((src) => { (0, eval)(src); }, autosolveSource);
}

/** Slice left edge stays put for 400 ms: the intro animation is over and the SDK accepts input. */
async function waitSettled(timeoutMs) {
  const started = Date.now();
  let last = null;
  let lastChange = started;
  while (Date.now() - started < timeoutMs) {
    const x = await page.evaluate(() => window.__gt4host.sliceLeft());
    if (x === null) {
      last = null;
      lastChange = Date.now();
    } else if (last === null || Math.abs(x - last) >= 0.6) {
      last = x;
      lastChange = Date.now();
    } else if (Date.now() - lastChange >= 400) {
      return { ok: true, x: round1(x), waitedMs: Date.now() - started };
    }
    await sleep(80);
  }
  return { ok: false, x: round1(last), waitedMs: Date.now() - started };
}

/**
 * `__gt4auto.measure()` resolves a Promise with the notch geometry. Its result is parked on the
 * page and polled rather than relied on through evaluate's return value.
 */
async function measure() {
  await page.evaluate(() => {
    window.__gt4measure = null;
    window.__gt4auto.measure({ timeoutMs: 8000 }).then((r) => { window.__gt4measure = r; });
  });
  const deadline = Date.now() + 20000;
  for (;;) {
    const m = await page.evaluate(() => window.__gt4measure);
    if (m) {
      return m;
    }
    if (Date.now() > deadline) {
      return { ok: false, reason: 'measure-timeout' };
    }
    await sleep(100);
  }
}

/**
 * Closed-loop drag, per `.agents/knowledge/geetest-automation.md` §4: step = 55% of what is left, clamped to [2, 55] CSS px, and
 * release once the slice is within 2.5 CSS px of the notch. The slice's live x is read back on
 * every step because the SDK shifts it when the press lands, so a distance computed up front
 * overshoots; the slider ignores leftward motion, so the step cap is what stops the pointer from
 * passing it.
 *
 * Input goes out through CDP `Input.dispatchMouseEvent`: those events are trusted (unlike
 * `dispatchEvent` from page JS) and each call returns immediately, so the drag keeps a human pace
 * instead of stalling on the agent-cursor animation that `page.mouse.move` runs.
 */
async function dragWithMouse(m) {
  const startX = m.btnRect.x + m.btnRect.w / 2;
  const startY = m.btnRect.y + m.btnRect.h / 2;
  // CDP Input.dispatchMouseEvent: trusted events, instant dispatch.
  // page.mouse.move goes through ego-browser's real input pipeline with cursor
  // animation (~900ms/call) which blows the 9s drag budget — CDP is instant and
  // we control pacing via explicit sleeps between moves.
  const send = async (type, x, y) => {
    const params = { type: type === 'mousePressed' ? 'mousePressed'
      : type === 'mouseReleased' ? 'mouseReleased' : 'mouseMoved',
      x, y, button: 'left', clickCount: type === 'mouseMoved' ? 0 : 1 };
    await page.cdp('Input.dispatchMouseEvent', params);
  };
  // Approach the handle in two short moves and settle on it: a press delivered while the panel is
  // still animating in is dropped by the SDK, and it shows up as a slice that never moves.
  const press = async () => {
    await send('mouseMoved', startX - 24, startY + 6, 0);
    await sleep(50 + Math.random() * 40);
    await send('mouseMoved', startX, startY, 0);
    await sleep(120 + Math.random() * 80);
    await send('mousePressed', startX, startY, 1);
    await sleep(80);
  };

  const steps = [];
  let presses = 1;
  let px = startX;
  let stuck = 0;
  let lastSliceX = m.sliceRect.x;
  let phase = Math.random() * Math.PI * 2;

  await press();
  const started = Date.now();
  while (Date.now() - started < dragTimeoutMs) {
    const sliceX = await page.evaluate(() => window.__gt4host.sliceLeft());
    if (sliceX === null) {
      await send('mouseReleased', px, startY, 0);
      return { ok: false, reason: 'slice-gone', steps, presses };
    }
    const remaining = m.notchLeft - sliceX;
    if (Math.abs(remaining) <= TOLERANCE_CSS) {
      await send('mouseReleased', px, startY, 0);
      return { ok: true, sliceX: round1(sliceX), remaining: round1(remaining), steps, presses };
    }
    if (remaining < -TOLERANCE_CSS) {
      // Past the notch the slider has nothing to pull against; stop and let the caller reload.
      await send('mouseReleased', px, startY, 0);
      return { ok: false, reason: 'overshoot', remaining: round1(remaining), steps, presses };
    }
    const step = Math.max(2, Math.min(55, remaining * 0.55));
    const target = px + step;
    // A real pointer emits a sample every few pixels; one 55 px jump per readback is the loudest
    // machine signature in the trace the SDK uploads with /verify. Split each step into 6–14 px
    // sub-moves so the recorded path looks like a hand.
    const subMoves = Math.max(1, Math.ceil(step / (6 + Math.random() * 8)));
    for (let i = 1; i <= subMoves; i += 1) {
      const x = px + (step * i) / subMoves;
      const travelled = x - startX;
      const jitter = Math.sin(travelled / 18 + phase) * Math.max(0.3, 1.1 - travelled / 300);
      await send('mouseMoved', x, startY + jitter, 1);
      if (i < subMoves) {
        await sleep(8 + Math.random() * 10);
      }
    }
    px = target;
    steps.push(round1(step));
    log('    step sliceX=' + round1(sliceX) + ' remaining=' + round1(remaining)
      + ' step=' + round1(step) + ' subMoves=' + subMoves + ' pointerX=' + round1(px));
    if (Math.abs(sliceX - lastSliceX) < 0.3) {
      stuck += 1;
    } else {
      stuck = 0;
      lastSliceX = sliceX;
    }
    // Two ways the slice stops following the pointer. It moved and then froze: the SDK dropped the
    // drag, and sitting out the timeout only delays the reload. It never moved at all: the press
    // missed the handle, and letting go to press again is the fix (the Android injector retried
    // after the same count).
    if (stuck >= 5 && Math.abs(lastSliceX - m.sliceRect.x) >= 0.3) {
      await send('mouseReleased', px, startY, 0);
      return { ok: false, reason: 'slice-stalled', sliceX: round1(sliceX), steps, presses };
    }
    if (stuck >= 6 && Math.abs(lastSliceX - m.sliceRect.x) < 0.3) {
      await send('mouseReleased', px, startY, 0);
      await sleep(180);
      await press();
      px = startX;
      stuck = 0;
      presses += 1;
      phase = Math.random() * Math.PI * 2;
      if (presses > 3) {
        await send('mouseReleased', px, startY, 0);
        return { ok: false, reason: 'press-not-registered', steps, presses };
      }
    }
    await sleep(16 + Math.random() * 14);
  }
  await send('mouseReleased', px, startY, 0);
  return { ok: false, reason: 'drag-timeout', steps, presses };
}

/** gt4-index's bridge calls: ready, result, fail, error. This is where the SDK names a failure. */
async function dumpBridge(name) {
  let messages = [];
  try {
    messages = await page.evaluate(() => window.__gt4msgs || []);
  } catch {
    messages = [];
  }
  await fs.writeFile(path.join(OUT_DIR, name), JSON.stringify(messages, null, 2));
}

async function dumpReports(name) {
  let reports = [];
  try {
    reports = await page.evaluate(() => (window.__gt4reports || []).map((s) => {
      try { return JSON.parse(s); } catch { return s; }
    }));
  } catch {
    reports = [];
  }
  await fs.writeFile(path.join(OUT_DIR, name), JSON.stringify(reports, null, 2));
}

async function waitValidate(timeoutMs) {
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    const v = await page.evaluate(() => window.__gt4host.validate());
    if (v && v.lot_number && v.captcha_output && v.pass_token && v.gen_time) {
      return v;
    }
    await sleep(120);
  }
  return null;
}

// ---------------------------------------------------------------------------------------------
// Attempt loop
// ---------------------------------------------------------------------------------------------
let solved = null;
let lastFailure = null;

try {
  for (let attemptNo = 1; attemptNo <= attempts && !solved; attemptNo += 1) {
    log('attempt ' + attemptNo + '/' + attempts + ': loading challenge');
    await openChallenge(attemptNo === 1);
    const settled = await waitSettled(settleTimeoutMs);
    log('  settled', settled);
    if (!settled.ok) {
      lastFailure = 'slice never settled';
      continue;
    }
    const m = await measure();
    const geometry = {
      ok: m.ok,
      reason: m.reason || null,
      score: m.score,
      gapImgX: m.gapImgX,
      imgW: m.imgW,
      scale: typeof m.scale === 'number' ? Math.round(m.scale * 1000) / 1000 : null,
      notchLeft: round1(m.notchLeft),
      sliceX: round1(m.sliceRect && m.sliceRect.x),
      sliceW: round1(m.sliceRect && m.sliceRect.w),
      btn: m.btnRect ? [round1(m.btnRect.x), round1(m.btnRect.y), round1(m.btnRect.w), round1(m.btnRect.h)] : null,
      bg: m.bgRect ? [round1(m.bgRect.x), round1(m.bgRect.y), round1(m.bgRect.w), round1(m.bgRect.h)] : null,
      innerWidth: m.innerWidth,
    };
    log('  measure', geometry);
    await fs.writeFile(path.join(OUT_DIR, `${runStamp}-attempt-${attemptNo}-measure.json`), JSON.stringify(m, null, 2));
    if (!m.ok) {
      lastFailure = 'measure failed: ' + (m.reason || 'unknown');
      await page.screenshot({ path: path.join(OUT_DIR, `${runStamp}-attempt-${attemptNo}-measure-fail.png`) });
      continue;
    }
    if (m.score < minScore) {
      lastFailure = 'weak match: score=' + m.score + ' < ' + minScore;
      await page.screenshot({ path: path.join(OUT_DIR, `${runStamp}-attempt-${attemptNo}-weak-match.png`) });
      continue;
    }
    const drag = await dragWithMouse(m);
    log('  drag', drag);
    if (!drag.ok) {
      // A challenge that ignored the drag is spent; keep its evidence and start a fresh one.
      await page.screenshot({ path: path.join(OUT_DIR, `${runStamp}-attempt-${attemptNo}-drag-fail.png`) });
      await dumpBridge(`${runStamp}-attempt-${attemptNo}-bridge.json`);
      await dumpBridge(`${runStamp}-attempt-${attemptNo}-bridge.json`);
      lastFailure = 'drag failed: ' + drag.reason;
      continue;
    }
    const validate = await waitValidate(resultTimeoutMs);
    if (!validate) {
      // A release that misses costs the challenge; reload for the next attempt.
      await dumpReports(`${runStamp}-attempt-${attemptNo}-reports.json`);
      await dumpBridge(`${runStamp}-attempt-${attemptNo}-bridge.json`);
      await page.screenshot({ path: path.join(OUT_DIR, `${runStamp}-attempt-${attemptNo}-no-result.png`) });
      lastFailure = 'no getValidate() within ' + resultTimeoutMs + ' ms';
      continue;
    }
    solved = { validate, geometry, drag, attemptNo };
  }
} finally {
  // The helper's own diagnostics: `settled`/`measure`/`slice` reports from gt4-autosolve.js.
  await dumpReports(`${runStamp}-reports.json`);
  server.closeAllConnections();
  server.close();
}

if (!solved) {
  log('FAIL ' + (lastFailure || 'no attempt ran'));
  await task.finish({ keep: [] });
  process.exit(1);
}

const v = solved.validate;
const result = {
  uuid,
  // Names `runner login --gee` reads (`.agents/knowledge/login-flow-contract.md` §5: the geevalidate body is camelCase).
  lotNumber: v.lot_number,
  captchaOutput: v.captcha_output,
  passToken: v.pass_token,
  genTime: v.gen_time,
  // The official SDK spelling, kept so the file can be diffed against getValidate()'s own output.
  lot_number: v.lot_number,
  captcha_output: v.captcha_output,
  pass_token: v.pass_token,
  gen_time: v.gen_time,
  captchaId,
  solvedAt: new Date().toISOString(),
  attempt: solved.attemptNo,
  dragSteps: solved.drag.steps.length,
  notchLeft: round1(solved.geometry.notchLeft),
  score: solved.geometry.score,
};
await fs.writeFile(RESULT_FILE, JSON.stringify(result, null, 2));
log('OK wrote ' + RESULT_FILE);
log(JSON.stringify(result, null, 2));
await task.finish({ keep: [] });
process.exit(0);
