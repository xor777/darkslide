/*
 * Darkslide — dev/colour-difference.js: CIEDE2000 for the checks that run in Node.
 *
 *   lab(rgb)      CIE Lab of a colour of linear sRGB, clipped to what a screen shows
 *   de00(a, b)    the difference of two such Lab colours
 */
'use strict';

var S = require('../js/spectral.js').spectral;

function lab(rgb) {
  var q = S.mul(S.TO_XYZ, rgb.map(function (v) { return Math.min(Math.max(v, 0), 1); })).map(function (v, i) {
    v /= S.D65[i];
    return v > 216 / 24389 ? Math.cbrt(v) : (24389 / 27 * v + 16) / 116;
  });
  return [116 * q[1] - 16, 500 * (q[0] - q[1]), 200 * (q[1] - q[2])];
}
function de00(x, y) {
  var rad = Math.PI / 180, mean = (Math.hypot(x[1], x[2]) + Math.hypot(y[1], y[2])) / 2, m7 = Math.pow(mean, 7), g = 1.5 - 0.5 * Math.sqrt(m7 / (m7 + 6103515625));
  var a1 = x[1] * g, a2 = y[1] * g, c1 = Math.hypot(a1, x[2]), c2 = Math.hypot(a2, y[2]);
  function hue(a, b) { return a || b ? (Math.atan2(b, a) / rad + 360) % 360 : 0; }
  var h1 = hue(a1, x[2]), h2 = hue(a2, y[2]), grey = c1 * c2 === 0, dh = grey ? 0 : h2 - h1;
  if (dh > 180) dh -= 360; else if (dh < -180) dh += 360;
  var h = grey ? h1 + h2 : Math.abs(h1 - h2) <= 180 ? (h1 + h2) / 2 : (h1 + h2 + (h1 + h2 < 360 ? 360 : -360)) / 2;
  var L = (x[0] + y[0]) / 2 - 50, C = (c1 + c2) / 2, C7 = Math.pow(C, 7);
  var T = 1 - 0.17 * Math.cos((h - 30) * rad) + 0.24 * Math.cos(2 * h * rad) + 0.32 * Math.cos((3 * h + 6) * rad) - 0.2 * Math.cos((4 * h - 63) * rad);
  var l = (y[0] - x[0]) / (1 + 0.015 * L * L / Math.sqrt(20 + L * L)), c = (c2 - c1) / (1 + 0.045 * C);
  var t = 2 * Math.sqrt(c1 * c2) * Math.sin(dh / 2 * rad) / (1 + 0.015 * C * T);
  var turn = -2 * Math.sqrt(C7 / (C7 + 6103515625)) * Math.sin(60 * Math.exp(-Math.pow((h - 275) / 25, 2)) * rad);
  return Math.sqrt(l * l + c * c + t * t + turn * c * t);
}

module.exports = { lab: lab, de00: de00 };
