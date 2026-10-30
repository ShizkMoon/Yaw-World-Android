import { chromium } from '/home/shizuku/.npm-global/lib/node_modules/playwright/index.mjs';
const browser = await chromium.connectOverCDP('http://127.0.0.1:9222');
const page = browser.contexts()[0].pages()[0];
const out = await page.evaluate(() => {
  const chain = [];
  let o = window.captchaObj;
  while (o && o !== Object.prototype) {
    chain.push(Object.getOwnPropertyNames(o));
    o = Object.getPrototypeOf(o);
  }
  const q = (s) => { const e = document.querySelector(s); if (!e) return null; const r = e.getBoundingClientRect(); return {cls: e.className, id: e.id, box: [r.x, r.y, r.width, r.height]}; };
  return {
    chain,
    scripts: [...document.scripts].map(s => s.src || '(inline)'),
    slider: q('[class*=slider]'),
    btn: q('[class*=btn]'),
    sliderHtml: document.querySelector('[class*=geetest_slider]')?.outerHTML?.slice(0, 3000),
    bgStyle: document.querySelector('[class*=geetest_bg]')?.getAttribute('style'),
    sliceStyle: document.querySelector('[class*=geetest_slice_]')?.getAttribute('style'),
    meta: { ua: navigator.userAgent, dpr: devicePixelRatio, vw: innerWidth, vh: innerHeight },
  };
});
console.log(JSON.stringify(out, null, 1).slice(0, 8000));
await browser.close();
