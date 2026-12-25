/*
 * FilmLab test picture: a synthetic chart for judging the engine.
 *
 *   FilmLab.testSource(width) -> { base, emissive, emissiveGain, expand, undoContrast,
 *                                  width, height, patches }
 *
 * The result can be handed to engine.setSource() as it is. Layout (3:2):
 *
 *   +------------------------------------------------------------------+
 *   | grey ramp, 16 steps from black to white                          |
 *   | the same ramp, continuous (banding)                              |
 *   +--------------------------------------+---------------------------+
 *   | six saturated patches   | 18 % grey  | night: a dark area with   |
 *   | six skin-like patches   | card       | three light sources of    |
 *   +--------------------------------------+ different size and colour |
 *   | hue sweep: tints, pure hues, shades  | (base + emissive layer)   |
 *   +--------------------------------------+---------------------------+
 *   | fine detail: gratings, star, text    | sky with a clipped sun    |
 *   +------------------------------------------------------------------+
 *
 * 'patches' lists every flat patch with its rectangle (px) and colour (sRGB bytes), so a
 * test can read the developed picture back at known places:
 *   { group: 'ramp' | 'pure' | 'natural' | 'skin' | 'grey', name, x, y, w, h, rgb }
 *
 * Like the demo scenes, the chart is a picture with an emissive layer: its lamps shine
 * through that layer, and the base picture is taken as it is (expand: 0), so white paper
 * in the chart prints as a light grey and only the lamps reach paper white. Pass a copy
 * with expand: 1 to see it treated like an ordinary photo instead (clipped whites are
 * stretched back out and small clipped areas glow).
 *
 *   FilmLab.testSource(width, 'backlit') -> { base, width, height }
 *
 * A second, photo-like picture without an emissive layer: a backlit landscape with a sky
 * that clips to white, bare branches and wires in front of it, a figure with light skin
 * and a white shirt, a red car with glints. It shows what the engine does to the clipped
 * areas of an ordinary photo, which the chart cannot.
 *
 *   FilmLab.testSource(width, 'dark') -> { base, expand, undoContrast, width, height, patches }
 *
 * Twenty flat grey patches: the nineteen darkest tones a file can hold that matter (code
 * values 0 to 8, then in growing steps up to 48) and 18 % grey. With exposure raised, these
 * show how exactly the GPU turns the stored sRGB values into light: that step is the
 * GPU's own, and not every GPU does it to the same number of bits. The pixels are written
 * byte by byte, so the code values are exact. 'patches' is as in the chart (group 'dark').
 *
 *   FilmLab.testSource(width, 'checker') -> { base, expand, undoContrast, width, height }
 *
 * A checkerboard of single black and white pixels (both edges are multiples of 16). Seen
 * at an eighth of its size it must come out as one flat tone that holds half the light of
 * white. It does only when the reduced copies of the picture (mipmaps) were averaged as
 * light, not as code values: those would give 21 % instead of 50 %.
 */
(function (root) {
  'use strict';

  var FilmLab = root.FilmLab = root.FilmLab || {};

  function css(rgb) { return 'rgb(' + rgb[0] + ',' + rgb[1] + ',' + rgb[2] + ')'; }

  function hsv(h, s, v) {
    var i = Math.floor(h * 6), f = h * 6 - i, p = v * (1 - s), q = v * (1 - f * s), t = v * (1 - (1 - f) * s);
    var c = [[v, t, p], [q, v, p], [p, v, t], [p, q, v], [t, p, v], [v, p, q]][((i % 6) + 6) % 6];
    return [Math.round(c[0] * 255), Math.round(c[1] * 255), Math.round(c[2] * 255)];
  }


  // A backlit landscape, drawn like a photo that a camera has already rendered: the sky
  // clips to white towards the horizon and everything in front of it is dark.
  function backlit(width) {
    var W = Math.max(480, Math.round(width || 1536)), H = Math.round(W * 2 / 3);
    var base = document.createElement('canvas');
    base.width = W;
    base.height = H;
    var b = base.getContext('2d'), u = W / 1536, i;

    // sky: blue at the top, clipped from a third of the way down
    var sky = b.createLinearGradient(0, 0, 0, 0.60 * H);
    sky.addColorStop(0, css([120, 164, 226]));
    sky.addColorStop(0.35, css([196, 220, 246]));
    sky.addColorStop(0.60, css([255, 255, 255]));
    sky.addColorStop(1, css([255, 255, 255]));
    b.fillStyle = sky;
    b.fillRect(0, 0, W, H);

    // hills in haze, then the ground
    b.fillStyle = css([148, 160, 172]);
    b.beginPath();
    b.moveTo(0, 0.56 * H);
    for (i = 0; i <= 24; i++) b.lineTo(W * i / 24, (0.555 - 0.035 * Math.sin(i * 0.9) * Math.sin(i * 0.37 + 1)) * H);
    b.lineTo(W, 0.62 * H); b.lineTo(0, 0.62 * H); b.closePath(); b.fill();
    var ground = b.createLinearGradient(0, 0.58 * H, 0, H);
    ground.addColorStop(0, css([112, 128, 74]));
    ground.addColorStop(1, css([44, 56, 30]));
    b.fillStyle = ground;
    b.fillRect(0, 0.58 * H, W, 0.42 * H);
    // a pale path, close to white without clipping
    b.fillStyle = css([226, 218, 204]);
    b.beginPath();
    b.moveTo(0.46 * W, 0.60 * H); b.lineTo(0.50 * W, 0.60 * H); b.lineTo(0.74 * W, H); b.lineTo(0.40 * W, H);
    b.closePath(); b.fill();

    // a bare tree: trunk and branches that get thinner, down to a single pixel
    b.strokeStyle = css([24, 19, 16]);
    b.lineCap = 'round';
    function branch(x, y, angle, length, width, depth) {
      var x2 = x + Math.cos(angle) * length, y2 = y + Math.sin(angle) * length;
      b.lineWidth = Math.max(1, width);
      b.beginPath(); b.moveTo(x, y); b.lineTo(x2, y2); b.stroke();
      if (depth > 0) {
        branch(x2, y2, angle - 0.42 - 0.07 * depth, length * 0.72, width * 0.62, depth - 1);
        branch(x2, y2, angle + 0.33 + 0.05 * depth, length * 0.76, width * 0.62, depth - 1);
      }
    }
    branch(0.20 * W, 0.86 * H, -Math.PI / 2 - 0.06, 0.25 * H, 20 * u, 6);

    // wires across the bright sky: 3, 2 and 1 px
    [3, 2, 1].forEach(function (w, j) {
      b.lineWidth = Math.max(1, w * u);
      b.beginPath();
      b.moveTo(0.42 * W, (0.22 + 0.05 * j) * H);
      b.quadraticCurveTo(0.70 * W, (0.34 + 0.05 * j) * H, W, (0.25 + 0.05 * j) * H);
      b.stroke();
    });
    // a pole
    b.fillStyle = css([30, 27, 25]);
    b.fillRect(Math.round(0.905 * W), Math.round(0.16 * H), Math.max(2, Math.round(9 * u)), Math.round(0.50 * H));

    // a figure: dark trousers, a white shirt with a clipped patch, light skin with a highlight
    var fx = 0.56 * W, fy = 0.60 * H;
    b.fillStyle = css([36, 40, 58]);
    b.fillRect(fx - 26 * u, fy + 150 * u, 52 * u, 150 * u);
    b.fillStyle = css([238, 238, 235]);
    b.fillRect(fx - 34 * u, fy + 36 * u, 68 * u, 122 * u);
    b.fillStyle = css([255, 255, 255]);
    b.fillRect(fx + 4 * u, fy + 44 * u, 26 * u, 60 * u);
    b.fillStyle = css([201, 157, 130]);
    b.beginPath(); b.arc(fx, fy, 30 * u, 0, 2 * Math.PI); b.fill();
    b.fillRect(fx - 10 * u, fy + 22 * u, 20 * u, 20 * u);
    b.fillStyle = css([243, 211, 194]);
    b.beginPath(); b.arc(fx + 9 * u, fy - 6 * u, 15 * u, 0, 2 * Math.PI); b.fill();
    b.fillStyle = css([40, 28, 22]);
    b.beginPath(); b.arc(fx, fy - 12 * u, 31 * u, Math.PI * 1.05, Math.PI * 1.95); b.fill();

    // a red car: saturated paint, a patch where the red channel clips, chrome glints
    var cx = 0.78 * W, cy = 0.80 * H;
    b.fillStyle = css([186, 30, 34]);
    b.fillRect(cx - 120 * u, cy - 28 * u, 240 * u, 62 * u);
    b.fillRect(cx - 66 * u, cy - 66 * u, 132 * u, 42 * u);
    b.fillStyle = css([255, 48, 40]);
    b.fillRect(cx - 110 * u, cy - 24 * u, 150 * u, 16 * u);
    b.fillStyle = css([150, 190, 224]);
    b.fillRect(cx - 56 * u, cy - 60 * u, 112 * u, 30 * u);
    b.fillStyle = css([22, 22, 24]);
    b.beginPath(); b.arc(cx - 72 * u, cy + 34 * u, 25 * u, 0, 2 * Math.PI); b.arc(cx + 72 * u, cy + 34 * u, 25 * u, 0, 2 * Math.PI); b.fill();
    b.fillStyle = css([255, 255, 255]);
    [[-116, -20, 3], [44, -62, 2.2], [112, -8, 4], [-20, -64, 1.6]].forEach(function (g) {
      b.beginPath(); b.arc(cx + g[0] * u, cy + g[1] * u, Math.max(1, g[2] * u), 0, 2 * Math.PI); b.fill();
    });

    return { base: base, width: W, height: H };
  }

  // A canvas of w x h px whose pixels are set one by one: rgbAt(x, y) -> [r, g, b] bytes.
  function exactCanvas(w, h, rgbAt) {
    var canvas = document.createElement('canvas');
    canvas.width = w;
    canvas.height = h;
    var ctx = canvas.getContext('2d'), image = ctx.createImageData(w, h), d = image.data, x, y, i = 0, c;
    for (y = 0; y < h; y++) {
      for (x = 0; x < w; x++, i += 4) {
        c = rgbAt(x, y);
        d[i] = c[0]; d[i + 1] = c[1]; d[i + 2] = c[2]; d[i + 3] = 255;
      }
    }
    ctx.putImageData(image, 0, 0);
    return canvas;
  }

  // The darkest tones as flat patches, five to a row.
  var DARK_CODES = [0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 20, 24, 28, 32, 40, 48];

  function dark(width) {
    var W = Math.max(160, Math.round((width || 640) / 5) * 5), cell = W / 5, H = cell * 4;
    var patches = DARK_CODES.map(function (v, i) {
      return { group: 'dark', name: 'code ' + v, x: (i % 5) * cell, y: Math.floor(i / 5) * cell, w: cell, h: cell, rgb: [v, v, v] };
    });
    patches.push({ group: 'grey', name: '18% grey', x: 4 * cell, y: 3 * cell, w: cell, h: cell, rgb: [118, 118, 118] });
    var base = exactCanvas(W, H, function (x, y) {
      return patches[Math.min(3, Math.floor(y / cell)) * 5 + Math.min(4, Math.floor(x / cell))].rgb;
    });
    return { base: base, expand: 0, undoContrast: 1.25, width: W, height: H, patches: patches };
  }

  function checker(width) {
    var W = Math.max(64, Math.round((width || 512) / 16) * 16), H = Math.max(48, Math.round(W * 0.75 / 16) * 16);
    var black = [0, 0, 0], white = [255, 255, 255];
    var base = exactCanvas(W, H, function (x, y) { return (x + y) % 2 ? white : black; });
    return { base: base, expand: 0, undoContrast: 1.25, width: W, height: H };
  }

  FilmLab.testSource = function (width, kind) {
    if (kind === 'backlit') return backlit(width);
    if (kind === 'dark') return dark(width);
    if (kind === 'checker') return checker(width);
    var W = Math.max(480, Math.round(width || 1536)), H = Math.round(W * 2 / 3);
    var base = document.createElement('canvas'), emissive = document.createElement('canvas');
    base.width = emissive.width = W;
    base.height = emissive.height = H;
    var b = base.getContext('2d'), e = emissive.getContext('2d');
    var patches = [];

    function X(f) { return Math.round(f * W); }
    function Y(f) { return Math.round(f * H); }

    // A flat patch between fractional corners; remembered in 'patches' when it has a group.
    function patch(group, name, x0, y0, x1, y1, rgb) {
      var x = X(x0), y = Y(y0), w = X(x1) - x, h = Y(y1) - y;
      b.fillStyle = css(rgb);
      b.fillRect(x, y, w, h);
      if (group) patches.push({ group: group, name: name, x: x, y: y, w: w, h: h, rgb: rgb });
    }

    // Surround: a neutral dark grey. The emissive layer is black where nothing shines.
    b.fillStyle = css([58, 58, 58]);
    b.fillRect(0, 0, W, H);
    e.fillStyle = '#000';
    e.fillRect(0, 0, W, H);

    var i, x0, x1;

    // ---- grey ramp: 16 steps, then the same range without steps -------------------------
    var L = 0.03, R = 0.97;
    for (i = 0; i < 16; i++) {
      x0 = L + (R - L) * i / 16;
      x1 = L + (R - L) * (i + 1) / 16;
      patch('ramp', 'step ' + i, x0, 0.035, x1, 0.150, [i * 17, i * 17, i * 17]);
    }
    var ramp = b.createLinearGradient(X(L), 0, X(R), 0);
    ramp.addColorStop(0, '#000');
    ramp.addColorStop(1, '#fff');
    b.fillStyle = ramp;
    b.fillRect(X(L), Y(0.158), X(R) - X(L), Y(0.198) - Y(0.158));

    // ---- colour patches ------------------------------------------------------------------
    var names = ['red', 'yellow', 'green', 'cyan', 'blue', 'magenta'];
    var pure = [[255, 0, 0], [255, 255, 0], [0, 255, 0], [0, 255, 255], [0, 0, 255], [255, 0, 255]];
    var natural = [[175, 54, 60], [231, 199, 31], [70, 148, 73], [8, 133, 161], [56, 61, 150], [187, 86, 149]];
    var skin = [[236, 196, 179], [194, 150, 130], [201, 157, 114], [160, 110, 78], [115, 82, 68], [74, 49, 40]];
    var PL = 0.03, PR = 0.455, gap = 0.006, pw = (PR - PL - 5 * gap) / 6;
    for (i = 0; i < 6; i++) {
      x0 = PL + i * (pw + gap);
      x1 = x0 + pw;
      // each saturated patch: the pure primary on top, a saturated but natural colour below
      patch('pure', 'pure ' + names[i], x0, 0.225, x1, 0.285, pure[i]);
      patch('natural', names[i], x0, 0.285, x1, 0.365, natural[i]);
      patch('skin', 'skin ' + (i + 1), x0, 0.380, x1, 0.520, skin[i]);
    }
    patch('grey', '18% grey', 0.470, 0.225, 0.560, 0.520, [118, 118, 118]);

    // ---- hue sweep: tints on top (value 1, rising saturation), then shades (falling value)
    var sx = X(0.03), sy = Y(0.545), sw = X(0.56) - sx, sh = Y(0.745) - sy;
    var sweep = b.createImageData(sw, sh), sd = sweep.data, px, py, c, k = 0;
    for (py = 0; py < sh; py++) {
      var t = py / (sh - 1);
      var sat = t < 0.35 ? 0.2 + 0.8 * (t / 0.35) : 1;
      var val = t < 0.35 ? 1 : 1 - 0.95 * ((t - 0.35) / 0.65);
      for (px = 0; px < sw; px++) {
        c = hsv(px / sw, sat, val);
        sd[k++] = c[0]; sd[k++] = c[1]; sd[k++] = c[2]; sd[k++] = 255;
      }
    }
    b.putImageData(sweep, sx, sy);

    // ---- fine detail ---------------------------------------------------------------------
    // Light and dark stay clear of pure white: the detail should not count as a light source.
    var hi = css([228, 228, 228]), lo = css([22, 22, 22]);
    var dx = X(0.03), dy = Y(0.770), dh = Y(0.965) - dy, dw = X(0.56) - dx;
    b.fillStyle = lo;
    b.fillRect(dx, dy, dw, dh);
    var gx = dx + Math.round(0.012 * W), half = Math.floor(dh / 2), line, n, blockW = Math.round(0.042 * W);
    for (line = 1; line <= 4; line++) {
      b.fillStyle = hi;
      // vertical lines on top, horizontal lines below, 1 to 4 px wide
      for (n = 0; n + line <= blockW; n += 2 * line) b.fillRect(gx + n, dy + 8, line, half - 12);
      for (n = 0; n + line <= half - 12; n += 2 * line) b.fillRect(gx, dy + half + 4 + n, blockW, line);
      gx += blockW + Math.round(0.008 * W);
    }
    // checkerboards, 1 px and 2 px
    for (line = 1; line <= 2; line++) {
      b.fillStyle = hi;
      for (py = 0; py + line <= dh - 16; py += line) {
        for (px = (py / line) % 2 ? line : 0; px + line <= blockW; px += 2 * line) b.fillRect(gx + px, dy + 8 + py, line, line);
      }
      gx += blockW + Math.round(0.008 * W);
    }
    // Siemens star
    var starR = Math.round(dh / 2 - 8), starX = gx + starR + Math.round(0.004 * W), starY = dy + Math.round(dh / 2), spokes = 28;
    b.fillStyle = hi;
    for (i = 0; i < spokes; i++) {
      b.beginPath();
      b.moveTo(starX, starY);
      b.arc(starX, starY, starR, (2 * i) * Math.PI / spokes, (2 * i + 1) * Math.PI / spokes);
      b.closePath();
      b.fill();
    }
    gx = starX + starR + Math.round(0.014 * W);
    // text, light on dark and dark on light
    var textW = dx + dw - gx - Math.round(0.008 * W);
    b.fillStyle = hi;
    b.fillRect(gx, dy + half, textW, dh - half - 8);
    b.textBaseline = 'top';
    var sizes = [0.022, 0.014, 0.010, 0.007], ty = dy + 8, ty2 = dy + half + 6;
    for (i = 0; i < sizes.length; i++) {
      var fs = Math.max(6, Math.round(sizes[i] * W));
      b.font = '600 ' + fs + 'px system-ui, -apple-system, "Segoe UI", Roboto, Arial, sans-serif';
      b.fillStyle = hi;
      b.fillText('Silver halide 400 \u2022 Проявка', gx + 4, ty, textW - 8);
      b.fillStyle = lo;
      b.fillText('Silver halide 400 \u2022 Проявка', gx + 4, ty2, textW - 8);
      ty += Math.round(fs * 1.25);
      ty2 += Math.round(fs * 1.25);
    }

    // ---- night: a dark area with three light sources -----------------------------------
    var nx = X(0.59), ny = Y(0.225), nw = X(0.97) - nx, nh = Y(0.745) - ny;
    var night = b.createLinearGradient(0, ny, 0, ny + nh);
    night.addColorStop(0, css([5, 6, 12]));
    night.addColorStop(1, css([15, 13, 19]));
    b.fillStyle = night;
    b.fillRect(nx, ny, nw, nh);
    // dim structure, to see what the veil does to shadow detail: blocks with faint windows
    var blocks = [[0.04, 0.50, 0.20, 1.00, 24], [0.24, 0.62, 0.40, 1.00, 34], [0.44, 0.44, 0.58, 1.00, 19], [0.76, 0.56, 0.96, 1.00, 28]];
    blocks.forEach(function (q) {
      var bx = nx + Math.round(q[0] * nw), by = ny + Math.round(q[1] * nh);
      var bw = Math.round((q[2] - q[0]) * nw), bh = Math.round((q[3] - q[1]) * nh);
      b.fillStyle = css([q[4], q[4], q[4] + 3]);
      b.fillRect(bx, by, bw, bh);
      b.fillStyle = css([q[4] + 26, q[4] + 22, q[4] + 12]);
      var cell = Math.max(6, Math.round(0.011 * W));
      for (var wy = by + cell; wy + cell < by + bh; wy += 2 * cell) {
        for (var wx = bx + cell; wx + cell < bx + bw; wx += 2 * cell) b.fillRect(wx, wy, Math.round(cell * 0.6), Math.round(cell * 0.8));
      }
    });
    // a shadow wedge along the bottom: 0 to 48 in 12 steps
    for (i = 0; i < 12; i++) {
      b.fillStyle = css([i * 4 + 2, i * 4 + 2, i * 4 + 2]);
      b.fillRect(nx + Math.round(nw * i / 12), ny + nh - Math.round(0.035 * nh), Math.ceil(nw / 12), Math.round(0.035 * nh));
    }
    // The lamps: clipped in the base picture, and with their real colour in the emissive layer.
    function lamp(fx, fy, radius, baseRgb, lightRgb) {
      var lx = nx + fx * nw, ly = ny + fy * nh;
      b.fillStyle = css(baseRgb);
      b.beginPath(); b.arc(lx, ly, radius, 0, 2 * Math.PI); b.fill();
      e.fillStyle = css(lightRgb);
      e.beginPath(); e.arc(lx, ly, radius, 0, 2 * Math.PI); e.fill();
    }
    lamp(0.27, 0.27, 0.030 * W, [255, 247, 226], [255, 205, 150]);     // large, warm
    lamp(0.70, 0.22, 0.013 * W, [255, 96, 104], [255, 30, 50]);        // medium, red neon
    lamp(0.63, 0.40, 0.0036 * W, [238, 245, 255], [170, 205, 255]);    // small, cool
    // a row of point lights, each under two pixels across
    var points = [[255, 190, 120], [255, 60, 60], [120, 255, 150], [120, 170, 255], [255, 255, 255], [255, 120, 255]];
    points.forEach(function (rgb, j) {
      lamp(0.12 + 0.152 * j, 0.90, Math.max(0.9, 0.0010 * W), [255, 255, 255], rgb);
    });

    // ---- sky: a smooth gradient with a sun that is clipped in the picture ---------------
    var kx = X(0.59), ky = Y(0.770), kw = X(0.97) - kx, kh = Y(0.965) - ky;
    var sky = b.createLinearGradient(0, ky, 0, ky + kh);
    sky.addColorStop(0, css([58, 104, 178]));
    sky.addColorStop(0.55, css([150, 178, 214]));
    sky.addColorStop(1, css([238, 206, 172]));
    b.fillStyle = sky;
    b.fillRect(kx, ky, kw, kh);
    b.save();
    b.beginPath(); b.rect(kx, ky, kw, kh); b.clip();
    var sunX = kx + 0.72 * kw, sunY = ky + 0.62 * kh, sunR = 0.42 * kh;
    var sun = b.createRadialGradient(sunX, sunY, 0, sunX, sunY, sunR);
    sun.addColorStop(0, 'rgba(255,255,255,1)');
    sun.addColorStop(0.22, 'rgba(255,255,250,1)');
    sun.addColorStop(0.45, 'rgba(255,240,205,0.55)');
    sun.addColorStop(1, 'rgba(255,225,180,0)');
    b.fillStyle = sun;
    b.fillRect(kx, ky, kw, kh);
    b.restore();

    return {
      base: base,
      emissive: emissive,
      emissiveGain: 24,
      expand: 0,
      undoContrast: 1.25,
      width: W,
      height: H,
      patches: patches
    };
  };

})(window);
