/*
 * Device-screenshot notch measurement, evaluated inside gt4-index.html.
 *
 * Fallback for when the page cannot read its own images (tainted canvas) and the verification
 * path for the canvas estimate: the host takes a device screenshot, crops the background picture
 * and the floating slice, and calls measureSlice() / measureGap() with raw RGBA rows encoded as
 * base64. Everything here is pixel arithmetic — no image files, no drawing, no screen taps.
 *
 * Crop layout: one row = width * 4 bytes, RGBA, top-to-bottom.
 */
(function (window) {
    'use strict';

    if (window.__gt4measure) {
        return;
    }

    function decodeRows(b64, width, height) {
        var binary = window.atob(b64);
        var bytes = new Uint8Array(binary.length);
        for (var i = 0; i < binary.length; i++) {
            bytes[i] = binary.charCodeAt(i);
        }
        return bytes.length >= width * height * 4 ? bytes : null;
    }

    function lum(data, i) {
        return 0.299 * data[i] + 0.587 * data[i + 1] + 0.114 * data[i + 2];
    }

    function isGlyph(data, i) {
        return data[i + 3] >= 180 && lum(data, i) < 235;
    }

    /** Box-downsamples an RGBA buffer by an integer factor. */
    function downscale(data, width, height, factor) {
        if (factor <= 1) {
            return { data: data, width: width, height: height };
        }
        var w = Math.floor(width / factor);
        var h = Math.floor(height / factor);
        var out = new Uint8Array(w * h * 4);
        for (var y = 0; y < h; y++) {
            for (var x = 0; x < w; x++) {
                var r = 0, g = 0, b = 0, a = 0;
                for (var dy = 0; dy < factor; dy++) {
                    for (var dx = 0; dx < factor; dx++) {
                        var i = (((y * factor + dy) * width) + (x * factor + dx)) * 4;
                        r += data[i]; g += data[i + 1]; b += data[i + 2]; a += data[i + 3];
                    }
                }
                var n = factor * factor;
                var o = (y * w + x) * 4;
                out[o] = r / n; out[o + 1] = g / n; out[o + 2] = b / n; out[o + 3] = a / n;
            }
        }
        return { data: out, width: w, height: h };
    }

    function factorFor(width, height, target) {
        return Math.max(1, Math.round(Math.max(width, height) / (target || 200)));
    }

    window.__gt4measure = {
        /** Bounding box of the solid glyph inside the slice crop. */
        measureSlice: function (b64, width, height) {
            var data = decodeRows(b64, width, height);
            if (!data) {
                return { ok: false, reason: 'short-data' };
            }
            var minX = width, minY = height, maxX = -1, maxY = -1, count = 0;
            for (var y = 0; y < height; y++) {
                for (var x = 0; x < width; x++) {
                    if (isGlyph(data, (y * width + x) * 4)) {
                        count++;
                        if (x < minX) { minX = x; }
                        if (x > maxX) { maxX = x; }
                        if (y < minY) { minY = y; }
                        if (y > maxY) { maxY = y; }
                    }
                }
            }
            if (count < 50 || maxX < minX) {
                return { ok: false, reason: 'no-glyph', count: count };
            }
            return { ok: true, x: minX, y: minY, w: maxX - minX + 1, h: maxY - minY + 1, count: count };
        },

        /**
         * Slides the slice glyph over the background crop and keeps the position with the
         * darkest background under the glyph and the brightness ring around it.
         * Coarse search on a downsampled copy, then a full-resolution refinement.
         */
        measureGap: function (b64, width, height, maskB64, maskWidth, maskHeight, maskX, maskY, maskW, maskH) {
            var data = decodeRows(b64, width, height);
            var mask = decodeRows(maskB64, maskWidth, maskHeight);
            if (!data || !mask) {
                return { ok: false, reason: 'short-data' };
            }

            var factor = factorFor(width, height, 200);
            var small = downscale(data, width, height, factor);
            var sw = small.width, sh = small.height, sd = small.data;
            var dark = new Float32Array(sw * sh);
            for (var j = 0, i = 0; j < sw * sh; j++, i += 4) {
                dark[j] = 255 - lum(sd, i);
            }

            var mw = Math.max(1, Math.floor(maskW / factor));
            var mh = Math.max(1, Math.floor(maskH / factor));
            var mx0 = Math.floor(maskX / factor);
            var my0 = Math.floor(maskY / factor);
            var points = [];
            for (var yy = 0; yy < mh; yy += 2) {
                for (var xx = 0; xx < mw; xx += 2) {
                    var mi = ((my0 + yy) * maskWidth + (mx0 + xx)) * 4;
                    if (mask[mi + 3] >= 180 && lum(mask, mi) < 235) {
                        points.push([xx, yy]);
                    }
                }
            }
            if (points.length < 20) {
                return { ok: false, reason: 'empty-mask' };
            }

            function scoreAt(x0, y0, w, h, d) {
                var sumIn = 0, sumOut = 0, nOut = 0;
                for (var p = 0; p < points.length; p++) {
                    sumIn += d[(y0 + points[p][1]) * w + (x0 + points[p][0])];
                }
                for (var ry = -3; ry < mh + 3; ry += 2) {
                    var y2 = y0 + ry;
                    if (y2 < 0 || y2 >= h) { continue; }
                    for (var rx = -3; rx < mw + 3; rx += 2) {
                        var x2 = x0 + rx;
                        if (x2 < 0 || x2 >= w) { continue; }
                        sumOut += d[y2 * w + x2];
                        nOut++;
                    }
                }
                return nOut ? (sumIn / points.length) - (sumOut / nOut) : -1e9;
            }

            var best = { score: -1e9, x: 0, y: 0 };
            var maxX = sw - mw, maxY = sh - mh;
            for (var y0 = 0; y0 <= maxY; y0++) {
                for (var x0 = 0; x0 <= maxX; x0++) {
                    var s = scoreAt(x0, y0, sw, sh, dark);
                    if (s > best.score) {
                        best = { score: s, x: x0, y: y0 };
                    }
                }
            }

            // full-resolution refinement around the coarse hit
            var fineDark = new Float32Array(width * height);
            for (var fj = 0, fi = 0; fj < width * height; fj++, fi += 4) {
                fineDark[fj] = 255 - lum(data, fi);
            }
            var finePoints = [];
            for (var fy = 0; fy < maskH; fy += 2) {
                for (var fx = 0; fx < maskW; fx += 2) {
                    var fmi = ((maskY + fy) * maskWidth + (maskX + fx)) * 4;
                    if (mask[fmi + 3] >= 180 && lum(mask, fmi) < 235) {
                        finePoints.push([fx, fy]);
                    }
                }
            }
            points = finePoints;
            mw = maskW;
            mh = maskH;
            var cx = best.x * factor, cy = best.y * factor;
            var fine = { score: best.score, x: cx, y: cy };
            var radius = factor + 2;
            for (var ry2 = Math.max(0, cy - radius); ry2 <= Math.min(height - mh, cy + radius); ry2++) {
                for (var rx2 = Math.max(0, cx - radius); rx2 <= Math.min(width - mw, cx + radius); rx2++) {
                    var fs = scoreAt(rx2, ry2, width, height, fineDark);
                    if (fs > fine.score) {
                        fine = { score: fs, x: rx2, y: ry2 };
                    }
                }
            }

            return {
                ok: true,
                x: fine.x,
                y: fine.y,
                score: Math.round(fine.score * 10) / 10,
                factor: factor,
                glyphW: maskW,
                glyphH: maskH,
                cropW: width,
                cropH: height,
            };
        },

        /**
         * Whole-window capture: maps the live page elements into window pixels using the
         * activity's CSS->view scale, then measures the background notch and the floating slice
         * glyph straight out of the screenshot. Returns the slider start point and drag distance
         * already converted to view pixels.
         */
        measureFromFull: function (width, height, b64, scale, geoJson) {
            var data = decodeRows(b64, width, height);
            if (!data) {
                return { ok: false, reason: 'short-data' };
            }
            // Geometry is passed in: the injected script's variables live in another scope.
            var geo = typeof geoJson === 'string' ? JSON.parse(geoJson) : geoJson;
            if (!geo || !geo.bg || !geo.btn || !geo.slice) {
                return { ok: false, reason: 'no-geometry' };
            }
            var px = function (v) { return Math.round(v * scale); };
            var bgX = px(geo.bg.x);
            var bgY = px(geo.bg.y);
            var bgW = px(geo.bg.w);
            var bgH = px(geo.bg.h);
            var slX = px(geo.slice.x);
            var slY = px(geo.slice.y);
            var slW = px(geo.slice.w);
            var slH = px(geo.slice.h);
            if (bgX < 0 || bgY < 0 || bgX + bgW > width || bgY + bgH > height ||
                slX < 0 || slY < 0 || slX + slW > width || slY + slH > height) {
                return { ok: false, reason: 'out-of-window', width: width, height: height };
            }

            var bgCrop = new Uint8Array(bgW * bgH * 4);
            for (var y = 0; y < bgH; y++) {
                var src = ((bgY + y) * width + bgX) * 4;
                bgCrop.set(data.subarray(src, src + bgW * 4), y * bgW * 4);
            }
            var slCrop = new Uint8Array(slW * slH * 4);
            for (var y2 = 0; y2 < slH; y2++) {
                var src2 = ((slY + y2) * width + slX) * 4;
                slCrop.set(data.subarray(src2, src2 + slW * 4), y2 * slW * 4);
            }

            var sliceBox = window.__gt4measure._sliceBounds(slCrop, slW, slH);
            if (!sliceBox.ok) {
                return { ok: false, reason: 'slice-' + sliceBox.reason };
            }
            var bgCropB64 = window.__gt4measure._toBase64(bgCrop);
            var slCropB64 = window.__gt4measure._toBase64(slCrop);
            var gap = window.__gt4measure.measureGap(
                bgCropB64, bgW, bgH, slCropB64, slW, slH,
                sliceBox.x, sliceBox.y, sliceBox.w, sliceBox.h);
            if (!gap.ok) {
                return { ok: false, reason: 'gap-' + gap.reason };
            }
            if (gap.score < 18) {
                return { ok: false, reason: 'weak-match', score: gap.score };
            }
            // Slice padding is the image's transparent border: the glyph starts
            // sliceBox.x inside the rendered slice box.
            // travel = (background notch position on screen) - (where the glyph rides now)
            var dx = (bgX + gap.x + sliceBox.x) - (slX + sliceBox.x);
            // Handle centre, matching GeeTestDrag.handleCentre on the canvas path.
            var btnX = px(geo.btn.x + geo.btn.w / 2);
            var btnY = px(geo.btn.y + geo.btn.h / 2);
            return {
                ok: true,
                dx: dx,
                gapX: gap.x,
                gapY: gap.y,
                score: gap.score,
                glyphW: sliceBox.w,
                glyphH: sliceBox.h,
                btnX: btnX,
                btnY: btnY,
                scale: scale,
                cropW: bgW,
                cropH: bgH,
            };
        },

        _toBase64: function (bytes) {
            var chunk = 0x8000;
            var out = '';
            for (var i = 0; i < bytes.length; i += chunk) {
                out += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
            }
            return window.btoa(out);
        },

        _sliceBounds: function (data, width, height) {
            var minX = width, minY = height, maxX = -1, maxY = -1, count = 0;
            for (var y = 0; y < height; y++) {
                for (var x = 0; x < width; x++) {
                    if (isGlyph(data, (y * width + x) * 4)) {
                        count++;
                        if (x < minX) { minX = x; }
                        if (x > maxX) { maxX = x; }
                        if (y < minY) { minY = y; }
                        if (y > maxY) { maxY = y; }
                    }
                }
            }
            if (count < 50 || maxX < minX) {
                return { ok: false, reason: 'no-glyph', count: count };
            }
            return { ok: true, x: minX, y: minY, w: maxX - minX + 1, h: maxY - minY + 1, count: count };
        },
    };
})(window);
