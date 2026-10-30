import { chromium } from '/home/shizuku/.npm-global/lib/node_modules/playwright/index.mjs';
const browser = await chromium.connectOverCDP('http://127.0.0.1:9222');
const page = browser.contexts()[0].pages()[0];
const BG = process.argv[2], SLICE = process.argv[3];
const res = await page.evaluate(async ([bgUrl, sliceUrl]) => {
  const load = (u) => new Promise((res, rej) => {
    const im = new Image(); im.crossOrigin = 'anonymous';
    im.onload = () => res(im); im.onerror = () => rej('err ' + u); im.src = u;
  });
  const grab = (im) => {
    const c = document.createElement('canvas'); c.width = im.naturalWidth; c.height = im.naturalHeight;
    const g = c.getContext('2d', { willReadFrequently: true }); g.drawImage(im, 0, 0);
    return g.getImageData(0, 0, c.width, c.height);
  };
  const bg = grab(await load(bgUrl));
  const sl = grab(await load(sliceUrl));
  const alphaHist = {}; let opaque = 0; let minX = 1e9, maxX = -1, minY = 1e9, maxY = -1;
  for (let y = 0; y < sl.height; y++) for (let x = 0; x < sl.width; x++) {
    const a = sl.data[(y * sl.width + x) * 4 + 3];
    alphaHist[a] = (alphaHist[a] || 0) + 1;
    if (a > 128) { opaque++; minX = Math.min(minX, x); maxX = Math.max(maxX, x); minY = Math.min(minY, y); maxY = Math.max(maxY, y); }
  }
  return { bg: [bg.width, bg.height], sl: [sl.width, sl.height], opaque, total: sl.width * sl.height,
           bbox: [minX, minY, maxX, maxY], alphaSample: Object.entries(alphaHist).slice(0, 12) };
}, [BG, SLICE]);
console.log(JSON.stringify(res));
await browser.close();
