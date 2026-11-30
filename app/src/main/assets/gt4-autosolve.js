/*
 * GeeTest v4 slider auto-solver, evaluated inside the bundled gt4-index.html page.
 *
 * Responsibility split (see `.agents/knowledge/geetest-automation.md`):
 *   - JS owns image work: read background/slice `background-image`, rebuild them in canvases,
 *     match the slice's silhouette against the background's dark fills on the slice's own row,
 *     and report the slider handle geometry.
 *   - Native owns input: the drag must arrive as a real MotionEvent because the GeeTest SDK
 *     ignores untrusted pointer events. `solve()` still exists for desktop debugging only.
 *   - When the canvas is tainted (no CORS on the image host) measure() reports it and the host
 *     falls back to measuring the notch from a device screenshot.
 */
(function (window) {
    'use strict';

    if (window.__gt4auto) {
        return;
    }

    var VERSION = 2;

    /** Box-blur radius (image px) defining the local background the notch fill is measured against. */
    var BLUR_RADIUS = 18;
    /** How far below local background a pixel must sit to count as fill, as a fraction of 255. */
    var DARK_CAP = 0.25;
    /** Binarization level on the capped darkness map, 0..1 of DARK_CAP. */
    var BIN_LEVEL = 0.15;
    /** Rows either side of the slice's row that the notch search visits. */
    var ROW_WINDOW = 26;
    /** Score penalty per image px of distance from the slice's row. */
    var ROW_PENALTY = 0.004;
    /** Shape (Jaccard) score below which the match is reported as weak. */
    var MIN_SHAPE = 0.42;

    /** CSS viewport width the page laid its captcha out for. */
    var pageWidthAtLoad = window.innerWidth;

    function report(payload) {
        try {
            var body = JSON.stringify(payload);
            if (window.JSInterface && window.JSInterface.gt4AutoReport) {
                window.JSInterface.gt4AutoReport(body);
            } else if (window.console && console.debug) {
                console.debug('gt4auto ' + body);
            }
        } catch (e) {
            /* reporting must never break the solve path */
        }
    }

    function byClass(name) {
        return document.querySelector('[class*="' + name + '"]');
    }

    function bgUrl(el) {
        if (!el) {
            return null;
        }
        var style = window.getComputedStyle(el).backgroundImage || '';
        var match = /url\("?([^")]+)"?\)/.exec(style);
        return match ? match[1] : null;
    }

    function rectOf(el) {
        var r = el.getBoundingClientRect();
        return { x: r.left, y: r.top, w: r.width, h: r.height };
    }

    var viewportScale = window.devicePixelRatio || 1;

    function loadImage(url) {
        return new Promise(function (resolve, reject) {
            var img = new Image();
            img.crossOrigin = 'anonymous';
            img.onload = function () { resolve(img); };
            img.onerror = function () { reject(new Error('image load failed')); };
            img.src = url;
        });
    }

    function toPixels(img) {
        var canvas = document.createElement('canvas');
        canvas.width = img.naturalWidth || img.width;
        canvas.height = img.naturalHeight || img.height;
        var ctx = canvas.getContext('2d', { willReadFrequently: true });
        if (!ctx) {
            return { tainted: true, reason: 'no-2d-context' };
        }
        ctx.drawImage(img, 0, 0);
        try {
            var data = ctx.getImageData(0, 0, canvas.width, canvas.height);
            return { w: canvas.width, h: canvas.height, data: data.data };
        } catch (e) {
            return { tainted: true, reason: String((e && e.name) || e) };
        }
    }

    function sliceGlyphLeft(slice) {
        var minX = slice.w;
        for (var y = 0; y < slice.h; y++) {
            for (var x = 0; x < minX; x++) {
                if (slice.data[(y * slice.w + x) * 4 + 3] >= 128) {
                    minX = x;
                    break;
                }
            }
        }
        return minX === slice.w ? 0 : minX;
    }

    function clampIndex(value, low, high) {
        return value < low ? low : value > high ? high : value;
    }

    /** Separable box blur over the luma plane: the local background a flat fill is measured against. */
    function boxBlur(src, w, h, radius) {
        var tmp = new Float32Array(w * h);
        var out = new Float32Array(w * h);
        var win = radius * 2 + 1;
        var x, y, sum;
        for (y = 0; y < h; y++) {
            var row = y * w;
            sum = 0;
            for (x = -radius; x <= radius; x++) {
                sum += src[row + clampIndex(x, 0, w - 1)];
            }
            for (x = 0; x < w; x++) {
                tmp[row + x] = sum / win;
                sum += src[row + clampIndex(x + radius + 1, 0, w - 1)]
                    - src[row + clampIndex(x - radius, 0, w - 1)];
            }
        }
        for (x = 0; x < w; x++) {
            sum = 0;
            for (y = -radius; y <= radius; y++) {
                sum += tmp[clampIndex(y, 0, h - 1) * w + x];
            }
            for (y = 0; y < h; y++) {
                out[y * w + x] = sum / win;
                sum += tmp[clampIndex(y + radius + 1, 0, h - 1) * w + x]
                    - tmp[clampIndex(y - radius, 0, h - 1) * w + x];
            }
        }
        return out;
    }

    /** Sum of [bin] inside a rect, via an integral image built with stride (w + 1). */
    function rectSum(ii, stride, x, y, rw, rh) {
        return ii[(y + rh) * stride + x + rw] - ii[y * stride + x + rw]
            - ii[(y + rh) * stride + x] + ii[y * stride + x];
    }

    /**
     * Locates the notch: the one blob whose silhouette is the slice's own, on the slice's own row.
     *
     * GeeTest v4 draws the hole as a flat dark copy of the piece, and plants two or three decoy
     * silhouettes in the picture — rotated or mirrored copies of the same shape. Averaging
     * darkness inside the mask cannot separate them: a decoy is exactly as dark as the hole, so
     * the old metric followed whichever blob was darkest and, on pictures where the darkest thing
     * was the picture's own subject, drifted to the origin (`gap-at-origin`). Two cues do separate
     * them. Shape: the mask must overlap the blob with the same outline, which a rotated copy
     * fails. Row: the SDK parks the piece at the hole's own y, so anything on another row is a
     * decoy by construction.
     *
     * @param expectedY hole row in image px (slice tile offset / image scale), or null to search
     *   the whole picture
     */
    function locateNotch(bg, slice, expectedY) {
        var W = bg.w, H = bg.h, sw = slice.w, sh = slice.h;
        if (sw >= W || sh >= H) {
            return null;
        }
        var luma = new Float32Array(W * H);
        var i, j;
        for (j = 0, i = 0; j < W * H; j++, i += 4) {
            luma[j] = 0.299 * bg.data[i] + 0.587 * bg.data[i + 1] + 0.114 * bg.data[i + 2];
        }
        var blur = boxBlur(luma, W, H, BLUR_RADIUS);
        // How far a pixel sits below its local background, capped: a high-contrast object in the
        // picture (a lamp post, a horizon) must not outweigh the hole's flat fill.
        var dark = new Float32Array(W * H);
        var bin = new Uint8Array(W * H);
        var ii = new Int32Array((W + 1) * (H + 1));
        var stride = W + 1;
        for (var y0 = 0; y0 < H; y0++) {
            var run = 0;
            for (var x0 = 0; x0 < W; x0++) {
                var idx = y0 * W + x0;
                var d = (blur[idx] - luma[idx]) / 255;
                d = d > DARK_CAP ? DARK_CAP : d < 0 ? 0 : d;
                dark[idx] = d;
                var on = d / DARK_CAP >= BIN_LEVEL ? 1 : 0;
                bin[idx] = on;
                run += on;
                ii[(y0 + 1) * stride + x0 + 1] = ii[y0 * stride + x0 + 1] + run;
            }
        }

        var offsetsX = new Int32Array(sw * sh);
        var offsetsY = new Int32Array(sw * sh);
        var area = 0;
        for (j = 0, i = 3; j < sw * sh; j++, i += 4) {
            if (slice.data[i] >= 128) {
                offsetsX[area] = j % sw;
                offsetsY[area] = (j - j % sw) / sw;
                area += 1;
            }
        }
        if (area < 300) {
            return null;
        }

        var hasRow = typeof expectedY === 'number' && isFinite(expectedY)
            && expectedY > -8 && expectedY < H;
        var rowY = hasRow ? Math.round(expectedY) : 0;
        var yFrom = hasRow ? Math.max(0, rowY - ROW_WINDOW) : 0;
        var yTo = hasRow ? Math.min(H - sh, rowY + ROW_WINDOW) : H - sh;
        var best = { shape: -1e9, x: 0, y: 0 };
        for (var y = yFrom; y <= yTo; y++) {
            var rowPenalty = hasRow ? ROW_PENALTY * Math.abs(y - expectedY) : 0;
            for (var x = 0; x + sw <= W; x++) {
                var inter = 0;
                for (var k = 0; k < area; k++) {
                    if (bin[(y + offsetsY[k]) * W + x + offsetsX[k]]) {
                        inter += 1;
                    }
                }
                var union = area + rectSum(ii, stride, x, y, sw, sh) - inter;
                var shape = union > 0 ? inter / union : 0;
                if (shape - rowPenalty > best.shape) {
                    best = { shape: shape - rowPenalty, x: x, y: y, raw: shape };
                }
            }
        }
        var inside = 0;
        for (var m = 0; m < area; m++) {
            inside += dark[(best.y + offsetsY[m]) * W + best.x + offsetsX[m]];
        }
        return {
            x: best.x,
            y: best.y,
            shape: best.raw,
            score: best.shape,
            area: area,
            fill: inside / area,
            expectedY: hasRow ? expectedY : null,
        };
    }

    function waitForElement(name, timeoutMs) {
        var deadline = Date.now() + timeoutMs;
        return new Promise(function (resolve, reject) {
            var poll = function () {
                var el = byClass(name);
                if (el && rectOf(el).w > 0) {
                    resolve(el);
                    return;
                }
                if (Date.now() > deadline) {
                    reject(new Error('missing ' + name));
                    return;
                }
                setTimeout(poll, 60);
            };
            poll();
        });
    }

    function makeEvent(family, type, x, y, target) {
        if (family === 'pointer') {
            return new PointerEvent(type, {
                bubbles: true, cancelable: true, composed: true,
                clientX: x, clientY: y, pointerId: 1, pointerType: 'touch', isPrimary: true,
                buttons: type === 'pointerup' ? 0 : 1,
            });
        }
        if (family === 'touch') {
            var touch = new Touch({
                identifier: 1, target: target,
                clientX: x, clientY: y, pageX: x, pageY: y, screenX: x, screenY: y,
            });
            var list = type === 'touchend' ? [] : [touch];
            return new TouchEvent(type, {
                bubbles: true, cancelable: true, composed: true,
                touches: list, targetTouches: list, changedTouches: [touch],
            });
        }
        return new MouseEvent(type, {
            bubbles: true, cancelable: true, composed: true,
            clientX: x, clientY: y, button: 0, buttons: type === 'mouseup' ? 0 : 1,
        });
    }

    function sleep(ms) {
        return new Promise(function (resolve) { setTimeout(resolve, ms); });
    }

    /** Desktop-debugging drag. Untrusted events never reach /verify; native injection does. */
    function scriptDrag(family, startX, startY, dx, durationMs, target) {
        var steps = 22 + Math.floor(Math.random() * 9);
        var phase = Math.random() * Math.PI * 2;
        var names = {
            pointer: ['pointerdown', 'pointermove', 'pointerup'],
            touch: ['touchstart', 'touchmove', 'touchend'],
            mouse: ['mousedown', 'mousemove', 'mouseup'],
        }[family];
        target.dispatchEvent(makeEvent(family, names[0], startX, startY, target));
        var run = function (index) {
            if (index > steps) {
                return Promise.resolve();
            }
            var t = index / steps;
            var eased = t < 0.65
                ? 0.5 * Math.pow(t / 0.65, 1.4)
                : 1 - Math.pow(1 - t, 3);
            target.dispatchEvent(makeEvent(family, names[1],
                startX + dx * Math.min(1, eased),
                startY + Math.sin(t * Math.PI * 2.1 + phase) * 0.8, target));
            return sleep((durationMs / steps) * (0.75 + Math.random() * 0.5))
                .then(function () { return run(index + 1); });
        };
        return run(1).then(function () {
            target.dispatchEvent(makeEvent(family, names[2], startX + dx, startY, target));
            return steps;
        });
    }

    window.__gt4auto = {
        version: VERSION,

        /**
         * Streams the slice's live x back to the host while a drag is in flight.
         *
         * The SDK nudges the slice by a few px when the press lands, so the release point cannot
         * be computed in advance: the host reads the last sample here and settles onto the notch.
         */
        watchSlice: function () {
            if (window.__gt4watch) {
                return;
            }
            var last = -1;
            var tick = function () {
                var slice = byClass('geetest_slice_');
                if (slice) {
                    var x = slice.getBoundingClientRect().x;
                    if (Math.abs(x - last) >= 0.5) {
                        last = x;
                        report({ type: 'slice', x: Math.round(x * 10) / 10 });
                    }
                }
                window.__gt4watch = window.requestAnimationFrame(tick);
            };
            window.__gt4watch = window.requestAnimationFrame(tick);
        },

        stopWatch: function () {
            if (window.__gt4watch) {
                window.cancelAnimationFrame(window.__gt4watch);
                window.__gt4watch = null;
            }
        },

        /**
         * Waits until the slice stops moving.
         *
         * The challenge plays an intro animation — the slice is parked at the right edge and
         * slides back to its start position — and the SDK ignores pointer input until it finishes.
         * Dragging during that window is silently dropped and `/verify` never runs, so the host
         * waits for this report before pressing.
         */
        waitSettled: function (options) {
            var opts = options || {};
            var started = performance.now();
            var last = null;
            var lastMoveAt = started;
            var tick = function () {
                var slice = byClass('geetest_slice_');
                var x = slice ? slice.getBoundingClientRect().x : null;
                var now = performance.now();
                if (x === null || last === null || Math.abs(x - last) >= 0.6) {
                    lastMoveAt = now;
                }
                if (x !== null && last !== null && now - lastMoveAt >= 400) {
                    report({ type: 'settled', ok: true, x: Math.round(x * 10) / 10, innerWidth: window.innerWidth });
                    return;
                }
                last = x;
                if (now - started > (opts.timeoutMs || 12000)) {
                    report({ type: 'settled', ok: false, x: last == null ? null : Math.round(last * 10) / 10, innerWidth: window.innerWidth });
                    return;
                }
                window.requestAnimationFrame(tick);
            };
            window.requestAnimationFrame(tick);
            return 'waiting';
        },

        /** Geometry + notch measurement. Resolves with diagnostics; never throws. */
        measure: function (options) {
            var opts = options || {};
            var result = { ok: false, version: VERSION };
            return Promise.all([
                waitForElement('geetest_bg', opts.timeoutMs || 6000),
                waitForElement('geetest_slice', opts.timeoutMs || 6000),
                waitForElement('geetest_btn', opts.timeoutMs || 6000),
            ]).then(function (els) {
                var bgEl = els[0], sliceEl = els[1], btnEl = els[2];
                var bgRect = rectOf(bgEl);
                if (window.innerWidth !== pageWidthAtLoad) {
                    // Geometry (and the SDK's own hit testing) belongs to the CSS viewport the page
                    // was laid out for; a resize leaves the old layout behind, so start over.
                    location.reload();
                    return { ok: false, reason: 'viewport-changed' };
                }
                var btnRect = rectOf(btnEl);
                result.bgRect = bgRect;
                result.btnRect = btnRect;
                result.sliceRect = rectOf(sliceEl);
                result.btnX = btnRect.x;
                result.btnY = btnRect.y;
                result.btnW = btnRect.w;
                result.btnH = btnRect.h;
                result.bgX = bgRect.x;
                result.bgY = bgRect.y;
                result.bgW = bgRect.w;
                result.bgH = bgRect.h;
                result.innerWidth = window.innerWidth;
                result.innerHeight = window.innerHeight;

                var urls = {
                    bg: bgUrl(bgEl),
                    slice: bgUrl(byClass('geetest_slice_bg')),
                };
                result.imageUrls = { bg: !!urls.bg, slice: !!urls.slice };
                if (!urls.bg || !urls.slice) {
                    result.reason = 'no-image-url';
                    return result;
                }
                return Promise.all([loadImage(urls.bg), loadImage(urls.slice)]).then(function (imgs) {
                    var bg = toPixels(imgs[0]);
                    var slice = toPixels(imgs[1]);
                    if (bg.tainted || slice.tainted) {
                        result.reason = 'canvas-tainted';
                        result.tainted = bg.reason || slice.reason;
                        return result;
                    }
                    var imageScale = bgRect.w / bg.w;
                    // The SDK parks the piece at the notch's own row, so the tile's offset from the
                    // background's top, divided by the image scale, is the row to look on.
                    var expectedY = (rectOf(sliceEl).y - bgRect.y) / imageScale;
                    var notch = locateNotch(bg, slice, expectedY);
                    if (!notch) {
                        result.reason = 'no-notch';
                        return result;
                    }
                    result.gapImgX = notch.x;
                    result.gapImgY = notch.y;
                    result.expectedY = notch.expectedY == null
                        ? null
                        : Math.round(notch.expectedY * 10) / 10;
                    result.fill = Math.round(notch.fill * 1000) / 1000;
                    // 0..100 so it reads like the old darkness score in logs
                    result.score = Math.round(notch.shape * 1000) / 10;
                    result.maskArea = notch.area;
                    result.imgW = bg.w;
                    result.scale = imageScale;
                    // The slice rides glyphX CSS px ahead of the button origin; the notch is where the
                    // glyph's left edge must land, so the handle travels gap - glyphX, not gap.
                    var glyphImgX = sliceGlyphLeft(slice);
                    result.glyphImgX = glyphImgX;
                    result.glyphOffsetX = glyphImgX * result.scale;
                    result.dx = result.scale * notch.x - result.glyphOffsetX;
                    // Where the slice element itself has to end up: its left edge sits on the notch.
                    // Measured in page CSS px, independent of how the slice image is scaled inside.
                    result.notchLeft = bgRect.x + result.scale * notch.x;
                    result.needDx = result.notchLeft - rectOf(sliceEl).x;
                    var minShape = opts.minShape != null ? opts.minShape : MIN_SHAPE;
                    if (notch.shape < minShape) {
                        result.reason = 'weak-match';
                    } else if (notch.x < 4) {
                        result.reason = 'gap-at-origin';
                    } else {
                        result.ok = true;
                        result.source = 'canvas';
                    }
                    return result;
                });
            }).catch(function (error) {
                result.reason = 'exception';
                result.message = String((error && error.message) || error);
                return result;
            }).then(function (final) {
                final.innerWidth = final.innerWidth || window.innerWidth;
                final.innerHeight = final.innerHeight || window.innerHeight;
                report({
                    type: 'measure',
                    ok: !!final.ok,
                    reason: final.reason || null,
                    gapX: final.gapImgX,
                    gapY: final.gapImgY,
                    expectedY: final.expectedY == null ? null : final.expectedY,
                    fill: final.fill == null ? null : final.fill,
                    dx: final.dx == null ? null : Math.round(final.dx * 10) / 10,
                    needDx: final.needDx == null ? null : Math.round(final.needDx * 10) / 10,
                    notchLeft: final.notchLeft == null ? null : Math.round(final.notchLeft * 10) / 10,
                    bgX: final.bgRect ? Math.round(final.bgRect.x * 10) / 10 : null,
                    imgW: final.imgW == null ? null : final.imgW,
                    sliceX: final.sliceRect ? Math.round(final.sliceRect.x * 10) / 10 : null,
                    sliceW: final.sliceRect ? Math.round(final.sliceRect.w * 10) / 10 : null,
                    glyphOffsetX: final.glyphOffsetX == null ? null : Math.round(final.glyphOffsetX * 10) / 10,
                    score: final.score,
                    scale: final.scale,
                    tainted: final.tainted || null,
                    // handle centre in CSS px; the host converts to view px and injects there
                    btnX: final.btnRect ? final.btnRect.x + final.btnRect.w / 2 : null,
                    btnY: final.btnRect ? final.btnRect.y + final.btnRect.h / 2 : null,
                    btnW: final.btnRect ? final.btnRect.w : null,
                    btnH: final.btnRect ? final.btnRect.h : null,
                    innerWidth2: window.innerWidth,
                });
                return final;
            });
        },

        /**
         * Desktop debugging only: measures, then drags with script-dispatched events.
         * The GeeTest SDK ignores untrusted events, so confirm the drag via /verify network
         * traffic before relying on this path anywhere.
         */
        solve: function (options) {
            var opts = options || {};
            var family = opts.family === 'pointer' || opts.family === 'mouse' ? opts.family : 'touch';
            return window.__gt4auto.measure(opts).then(function (m) {
                if (!m.ok) {
                    return m;
                }
                var boxEl = byClass('geetest_box') || byClass('geetest_bg');
                var startX = m.btnRect.x + m.btnRect.w / 2;
                var startY = m.btnRect.y + m.btnRect.h / 2;
                return scriptDrag(family, startX, startY, m.dx, 620, boxEl).then(function (steps) {
                    m.family = family;
                    m.steps = steps;
                    return m;
                });
            });
        },

        /** Height of the current slice, used to sanity-check screenshot measurements. */
        debug: function () {
            return {
                version: VERSION,
                bg: rectOf(byClass('geetest_bg') || document.body),
                slice: rectOf(byClass('geetest_slice') || document.body),
                btn: rectOf(byClass('geetest_btn') || document.body),
            };
        },
    };
})(window);
