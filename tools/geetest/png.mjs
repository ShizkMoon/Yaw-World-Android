import fs from 'node:fs';
import zlib from 'node:zlib';

export function decodePNG(path) {
  const b = fs.readFileSync(path);
  let off = 8, w = 0, h = 0, bd = 0, ct = 0; const idat = [];
  while (off < b.length) {
    const len = b.readUInt32BE(off); const type = b.toString('ascii', off + 4, off + 8);
    const data = b.subarray(off + 8, off + 8 + len);
    if (type === 'IHDR') { w = data.readUInt32BE(0); h = data.readUInt32BE(4); bd = data[8]; ct = data[9]; }
    else if (type === 'IDAT') idat.push(data);
    else if (type === 'IEND') break;
    off += 12 + len;
  }
  const bpp = ct === 6 ? 4 : ct === 2 ? 3 : 1;
  const raw = zlib.inflateSync(Buffer.concat(idat));
  const stride = w * bpp;
  const out = Buffer.alloc(h * stride);
  let p = 0;
  for (let y = 0; y < h; y++) {
    const f = raw[p++];
    const line = raw.subarray(p, p + stride); p += stride;
    const prev = y > 0 ? out.subarray((y - 1) * stride, y * stride) : Buffer.alloc(stride);
    const cur = out.subarray(y * stride, (y + 1) * stride);
    for (let x = 0; x < stride; x++) {
      const a = x >= bpp ? cur[x - bpp] : 0, bb = prev[x], c = x >= bpp ? prev[x - bpp] : 0;
      let v = line[x];
      if (f === 1) v += a; else if (f === 2) v += bb; else if (f === 3) v += (a + bb) >> 1;
      else if (f === 4) { const pa = Math.abs(bb - c), pb = Math.abs(a - c), pc = Math.abs(a + bb - 2 * c); v += (pa <= pb && pa <= pc) ? a : (pb <= pc ? bb : c); }
      cur[x] = v & 255;
    }
  }
  return { w, h, bpp, data: out };
}

if (process.argv[2]) {
  const im = decodePNG(process.argv[2]);
  const gray = (x, y) => { const i = (y * im.w + x) * im.bpp; return (im.data[i] * 0.299 + im.data[i + 1] * 0.587 + im.data[i + 2] * 0.114) | 0; };
  const chars = ' .:-=+*#%@';
  console.log(`# ${process.argv[2]} ${im.w}x${im.h}`);
  const stepX = Math.max(1, Math.ceil(im.w / 100)), stepY = Math.max(1, Math.ceil(im.h / 45));
  for (let y = 0; y < im.h; y += stepY) {
    let line = '';
    for (let x = 0; x < im.w; x += stepX) line += chars[Math.min(9, gray(x, y) * 10 / 256 | 0)];
    console.log(line);
  }
}
