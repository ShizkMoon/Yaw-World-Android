import { chromium } from '/home/shizuku/.npm-global/lib/node_modules/playwright/index.mjs';
const browser = await chromium.connectOverCDP('http://127.0.0.1:9222');
const page = browser.contexts()[0].pages()[0];
const out = await page.evaluate(() => {
  const walk = (el, depth) => {
    if (depth > 12 || !el) return null;
    const r = el.getBoundingClientRect();
    const node = {
      tag: el.tagName.toLowerCase(),
      id: el.id || undefined,
      cls: el.className && typeof el.className === 'string' ? el.className.slice(0, 160) : undefined,
      box: [Math.round(r.x), Math.round(r.y), Math.round(r.width), Math.round(r.height)],
      style: el.getAttribute('style') || undefined,
      src: el.src ? el.src.slice(0, 200) : undefined,
      w: el.width ?? undefined, h: el.height ?? undefined,
      kids: [],
    };
    for (const c of el.children) { const k = walk(c, depth + 1); if (k) node.kids.push(k); }
    return node;
  };
  return {
    body: walk(document.body, 0),
    scripts: [...document.scripts].map(s => s.src),
    windows: Object.keys(window).filter(k => /geetest|gt_|Gt|captcha/i.test(k)),
  };
});
console.log(JSON.stringify(out, null, 1).slice(0, 12000));
await browser.close();
