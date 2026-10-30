import { decodePNG } from './png.mjs';
import zlib from 'node:zlib';
import fs from 'node:fs';
// encode PNG from RGBA
function crc32(buf){let c,crc=~0;for(let n=0;n<buf.length;n++){c=(crc^buf[n])&0xff;for(let k=0;k<8;k++)c=c&1?0xedb88320^(c>>>1):c>>>1;}return ~c;}
function chunk(type,data){const b=Buffer.alloc(8+data.length+4);b.writeUInt32BE(data.length,0);b.write(type,4,'ascii');data.copy(b,8);const crcbuf=Buffer.concat([Buffer.from(type,'ascii'),data]);b.writeUInt32BE(crc32(crcbuf)>>>0,8+data.length);return b;}
function encodePNG(w,h,rgba){
  const raw=Buffer.alloc(h*(w*4+1));
  for(let y=0;y<h;y++){raw[y*(w*4+1)]=0;rgba.copy(raw,y*(w*4+1)+1,y*w*4,(y+1)*w*4);}
  const ihdr=Buffer.alloc(13);ihdr.writeUInt32BE(w,0);ihdr.writeUInt32BE(h,4);ihdr[8]=8;ihdr[9]=6;
  return Buffer.concat([Buffer.from([137,80,78,71,13,10,26,10]),chunk('IHDR',ihdr),chunk('IDAT',zlib.deflateSync(raw)),chunk('IEND',Buffer.alloc(0))]);
}
export function savePNG(path,w,h,rgba){fs.writeFileSync(path,encodePNG(w,h,rgba));}
const [src,x0,y0,x1,y1,scale,out]=process.argv.slice(2);
const im=decodePNG(src);
const X0=+x0,Y0=+y0,X1=+x1,Y1=+y1,S=+scale;
const cw=(X1-X0)*S, ch=(Y1-Y0)*S;
const buf=Buffer.alloc(cw*ch*4);
for(let y=0;y<ch;y++)for(let x=0;x<cw;x++){const sx=X0+Math.floor(x/S),sy=Y0+Math.floor(y/S);const i=(sy*im.w+sx)*im.bpp;const o=(y*cw+x)*4;buf[o]=im.data[i];buf[o+1]=im.data[i+1];buf[o+2]=im.data[i+2];buf[o+3]=255;}
savePNG(out,cw,ch,buf);
console.log('saved',out,cw,ch);
