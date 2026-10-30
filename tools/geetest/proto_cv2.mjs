import { decodePNG } from './png.mjs';
const [bgP, slP] = process.argv.slice(2);
const bg = decodePNG(bgP), sl = decodePNG(slP);
const W = bg.w, H = bg.h, w = sl.w, h = sl.h;
const bgAt = (x, y, c) => bg.data[(y * W + x) * bg.bpp + c];
const slAt = (x, y, c) => sl.data[(y * w + x) * sl.bpp + c];
const pts = [];
for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) if (slAt(x, y, 3) === 255) pts.push([x, y]);
console.log('fully opaque pts', pts.length);
const score = (dx, dy) => {
  let sad = 0, exact = 0;
  for (const [x, y] of pts) {
    let d = 0;
    for (let c = 0; c < 3; c++) { const v = Math.abs(slAt(x, y, c) - bgAt(dx + x, dy + y, c)); sad += v; d += v; }
    if (d === 0) exact++;
  }
  return { sad: sad / (pts.length * 3), exact: exact / pts.length };
};
const out = [];
for (let dy = 0; dy + h <= H; dy++) for (let dx = 0; dx + w <= W; dx++) out.push({ dx, dy, ...score(dx, dy) });
out.sort((a, b) => a.sad - b.sad);
console.log('best by SAD:'); for (const r of out.slice(0, 6)) console.log(JSON.stringify({ dx: r.dx, dy: r.dy, sad: +r.sad.toFixed(2), exact: +r.exact.toFixed(3) }));
out.sort((a, b) => b.exact - a.exact);
console.log('best by exact:'); for (const r of out.slice(0, 6)) console.log(JSON.stringify({ dx: r.dx, dy: r.dy, sad: +r.sad.toFixed(2), exact: +r.exact.toFixed(3) }));
