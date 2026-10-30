import { chromium } from '/home/shizuku/.npm-global/lib/node_modules/playwright/index.mjs';
import fs from 'node:fs';

const browser = await chromium.connectOverCDP('http://127.0.0.1:9222');
const ctx = browser.contexts()[0];
const pages = ctx.pages();
const page = pages[0];
console.log('title:', await page.title());
console.log('url:', page.url());
const out = await page.evaluate(() => {
  const co = window.captchaObj;
  const describe = (o) => {
    const res = {};
    if (!o) return res;
    for (const k in o) {
      let v;
      try { v = o[k]; } catch (e) { v = 'ERR ' + e; }
      res[k] = typeof v === 'function' ? `[fn arity=${v.length}]` : v;
    }
    return res;
  };
  return {
    hasCaptchaObj: !!co,
    own: co ? Object.getOwnPropertyNames(co) : null,
    proto: co ? Object.getOwnPropertyNames(Object.getPrototypeOf(co)) : null,
    values: describe(co),
    keys: co ? Object.keys(co) : null,
  };
});
console.log(JSON.stringify(out, null, 2));
await browser.close();
