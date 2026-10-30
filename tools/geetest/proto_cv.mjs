import { decodePNG } from './png.mjs';
import { execSync } from 'node:child_process';

const [bgP, slP] = process.argv.slice(2);
const bg = decodePNG(bgP), sl = decodePNG(slP);
const W = bg.w, H = bg.h, w = sl.w, h = sl.h;
const bgAt = (x, y, c) => bg.data[(y * W + x) * bg.bpp + c];
const slAt = (x, y, c) => sl.data[(y * w + x) * sl.bpp + c];

// mask from slice alpha
let n = 0, sumC = [0, 0, 0], sumC2 = [0, 0, 0], minX=1e9,maxX=-1,minY=1e9,maxY=-1;
for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
  const a = slAt(x, y, 3);
  if (a > 240) { n++;
    for (let c = 0; c < 3; c++) { const v = slAt(x, y, c); sumC[c] += v; sumC2[c] += v * v; }
    minX=Math.min(minX,x);maxX=Math.max(maxX,x);minY=Math.min(minY,y);maxY=Math.max(maxY,y);
  }
}
const meanC = sumC.map(s => s / n);
const varC = sumC2.map((s, c) => s / n - meanC[c] ** 2);
console.log('mask px', n, 'bbox', [minX,minY,maxX,maxY], 'mean', meanC.map(v=>v|0), 'std', varC.map(v=>Math.sqrt(v)|0));

// NCC: for each candidate (dx,dy), compute correlation of slice-only-mask pixels with bg
const results = [];
for (let dy = 0; dy + h <= H; dy++) {
  for (let dx = 0; dx + w <= W; dx++) {
    let sX = [0,0,0], sX2 = [0,0,0], sXY = [0,0,0], m = 0;
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      if (slAt(x, y, 3) <= 240) continue;
      m++;
      for (let c = 0; c < 3; c++) { const a = slAt(x, y, c), b = bgAt(dx + x, dy + y, c); sX[c]+=b; sX2[c]+=b*b; sXY[c]+=a*b; }
    }
    let corr = 0, cnt = 0;
    for (let c = 0; c < 3; c++) {
      const meanB = sX[c] / m, varB = sX2[c] / m - meanB * meanB;
      const cov = sXY[c] / m - meanC[c] * meanB;
      if (varC[c] > 1 && varB > 1) { corr += cov / Math.sqrt(varC[c] * varB); cnt++; }
    }
    results.push({ dx, dy, corr: corr / Math.max(1, cnt) });
  }
}
results.sort((a, b) => b.corr - a.corr);
console.log('top10:'); for (const r of results.slice(0, 10)) console.log(JSON.stringify({ ...r, corr: +r.corr.toFixed(4) }));
