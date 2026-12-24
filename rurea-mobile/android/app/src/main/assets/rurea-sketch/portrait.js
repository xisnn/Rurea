// The sketch call portrait: one picture bent on a grid, moved from pose to pose the way
// hand-drawn stickers are. A pose is reached in a flick, overshoots, and is then held.
// Lengths are pixels of the 864 x 720 picture unless a name says otherwise.

const query = new URLSearchParams(location.search);
const who = query.get('who') === 'hotaru' ? 'hotaru' : 'rurea';
const PIC_W = 864;
const PIC_H = 720;

const GIRL = {
  hotaru: {
    neck: [426, 535], chin: 505, face: [389, 400],
    mouth: [399, 462, 34, 23], roll: -13.6,
    bun: [590, 170], tassel: [553, 262, 553, 368], ribbon: [592, 255, 672, 352],
    still: [], hands: [],
    cut: x => 655 - (x - 432) * 0.05,
    sides: [[58, 430], [770, 300]],
    flowers: [[34, 215, 22], [828, 395, 25], [790, 590, 17], [40, 600, 15]],
    day: { ink: '#762c42', flower: '#f29ab6', top: '#fffdfb', low: '#fdeef2' },
    night: { ink: '#f3c6d5', flower: '#c9708f', top: '#2b1b28', low: '#1c111a', moon: '#ecd0da', light: [0.98, 0.93, 0.95] },
  },
  rurea: {
    neck: [438, 590], chin: 562, face: [428, 482],
    mouth: [434, 529, 37, 25], roll: -10,
    bun: [395, 205], tassel: [250, 288, 226, 425], ribbon: [214, 330, 117, 440],
    // Raised hands sit beside the face and must not turn with it.
    still: [[150, 545, 95], [705, 490, 105]], hands: [[222, 600, 150, 500], [612, 560, 712, 470]],
    cut: x => 668 - (x - 432) * 0.05,
    sides: [[40, 330], [775, 320]],
    flowers: [[20, 450, 22], [835, 410, 24], [812, 610, 17], [44, 625, 15]],
    day: { ink: '#34284e', flower: '#b3a0ea', top: '#fffdfb', low: '#f3eefb' },
    night: { ink: '#d8cbf3', flower: '#8b77c4', top: '#251d35', low: '#181223', moon: '#d5caec', light: [0.95, 0.93, 0.97] },
  },
}[who];

const clamp = (v, low = 0, high = 1) => (v < low ? low : v > high ? high : v);
const ease = (a, b, x) => { const t = clamp((x - a) / (b - a)); return t * t * (3 - 2 * t); };
const between = (a, b) => a + Math.random() * (b - a);

/* ---- talking to the app: the same messages as the 2.5D portrait ---- */

const startedAt = performance.now();
let mode = 'idle';
let night = query.get('bg') !== 'daylight';
let paused = false;
let reduced = false;
let ready = false;

const send = message => {
  const host = window.ReactNativeWebView;
  if (host) host.postMessage(JSON.stringify(message));
};
const scene = () => (night ? 'courtyard' : 'daylight');
const sendReady = () => {
  ready = true;
  send({ type: 'ready', loadMs: Math.round(performance.now() - startedAt), activeBackground: scene(),
    backgroundMode: scene(), bundleBytes: 0, layerCount: 3, renderer: 'WebGL sketch' });
};
const sendState = () => send({ type: 'stateChanged', mode, activeBackground: scene(), backgroundMode: scene(),
  paused, reducedMotion: reduced, customBackgroundActive: false });
const sendError = (code, error, recoverable) => {
  ready = false;
  send({ type: 'error', code, message: String((error && error.message) || error).slice(0, 200), recoverable });
};

/* ---- movement ---- */

const DAMP = 8.5;
const SPEED = 14;
const flick = t => (t <= 0 ? 0 : 1 - Math.exp(-DAMP * t) * (Math.cos(SPEED * t) + (DAMP / SPEED) * Math.sin(SPEED * t)));

/** A value that flicks to each new target and holds it. */
class Pose {
  constructor() { this.value = 0; this.speed = 0; this.to = 0; }
  step(dt) {
    for (let left = dt; left > 0; left -= 0.008) {
      const h = Math.min(left, 0.008);
      this.speed += ((DAMP * DAMP + SPEED * SPEED) * (this.to - this.value) - 2 * DAMP * this.speed) * h;
      this.value += this.speed * h;
    }
    return this.value;
  }
  jump(to) { this.value = this.to = to; this.speed = 0; }
}

const tilt = new Pose();
const turn = new Pose();
const lift = new Pose();
const pops = []; // flowers, ticks and dots that come and go
let queue = [];
let clock = 0;
let next = 0.8; // seconds until the next pose
let joy = 0; // seconds of smiling eyes left
let hop = 9;
let wave = 9;
let pokedAt = -9;
let blinkFor = 9;
let blinkAt = 1.4;
let shut = 0;
let mouth = 0;
let level = 0;
let heard = 0; // loudness the app measured
let heardAt = -9;
let trail = 0; // the hair's own angle; it follows the head late
let trailSpeed = 0;
let now = null; // the pose being drawn

function strike(angle, side = 0, up = 0, calm = false) {
  const from = tilt.to;
  tilt.to = angle;
  turn.to = side;
  lift.to = up;
  if (calm || Math.abs(angle - from) <= 5) return;
  hop = 0;
  const left = angle < from;
  const [x, y] = GIRL.sides[left ? 0 : 1];
  pops.push({ kind: 'ticks', x, y: y - 95 + between(-8, 8), side: left ? -1 : 1, age: 0, life: 0.95 });
}

function popFlower() {
  const [x, y] = GIRL.sides[Math.random() < 0.5 ? 0 : 1];
  pops.push({ kind: 'flower', x: x + between(-14, 14), y: y + between(-30, 90), turn: between(-0.4, 0.4), size: between(19, 26), age: 0, life: 1.7 });
}

/** Picks the next pose of this call state and how long it is held. */
function decide() {
  if (mode === 'idle') {
    if (Math.random() < 0.4) {
      const first = tilt.to < 0 ? 7 : -7;
      joy = between(1.7, 2.3);
      strike(first);
      popFlower();
      next = 0.62;
      queue = [[-first, 0, 0, 0.62], [first, 0, 0, 0.8], [0, 0, 0, between(1.6, 2.6)]];
    } else {
      strike(between(-6, 6), between(-1, 1));
      next = between(1.5, 2.8);
    }
  } else if (mode === 'listening') {
    strike(tilt.to < -5 ? -3 : -8, -0.7, -4);
    next = between(1.5, 2.6);
    if (Math.random() < 0.3) joy = 0.9;
  } else if (mode === 'thinking') {
    strike(tilt.to > 6 ? 4 : 9, 1.2, -6, true);
    next = between(1.6, 2.4);
    const [x, y] = GIRL.sides[1];
    for (let i = 0; i < 3; i++) pops.push({ kind: 'dot', x: x - 46 + i * 30, y: y - 120 - i * 9, size: 8, age: -i * 0.22, life: 1.5 });
  } else {
    const side = tilt.to <= 0 ? 1 : -1;
    strike(side * between(3, 8), side * between(0.2, 1));
    next = between(0.7, 1.5);
    if (Math.random() < 0.35) { joy = between(0.8, 1.4); popFlower(); }
  }
}

function poke() {
  pokedAt = clock;
  joy = 1.6;
  wave = 0;
  strike(tilt.to < 0 ? 8 : -8, 0, -8);
  next = 1.1;
  queue = [[0, 0, 0, 1.6]];
  popFlower();
  popFlower();
}

/** The measured loudness, or an even mumble when the voice reports none. */
function loudness() {
  if (mode !== 'speaking') return 0;
  if (clock - heardAt < 0.3) return Math.pow(heard, 0.8) * (0.8 + 0.2 * Math.sin(clock * 24));
  if (clock - heardAt < 0.8) return 0;
  const word = Math.sin(clock * 2.1) + Math.sin(clock * 1.27 + 1) > -0.75;
  return word ? clamp(0.28 + 0.5 * Math.abs(Math.sin(clock * 9.3)) * (0.6 + 0.4 * Math.sin(clock * 3.7)) + 0.25 * Math.sin(clock * 15.1)) : 0;
}

function step(dt) {
  clock += dt;
  next -= dt;
  if (next <= 0) {
    if (queue.length) {
      const [angle, side, up, hold] = queue.shift();
      strike(angle, side, up);
      next = hold;
    } else decide();
  }
  if (clock > blinkAt) { blinkFor = 0; blinkAt = clock + (Math.random() < 0.2 ? 0.32 : between(2, 4.6)); }
  blinkFor += dt;
  joy -= dt;
  hop += dt;
  wave += dt;
  const angle = tilt.step(dt);
  const side = turn.step(dt);
  const up = lift.step(dt);
  for (let left = dt; left > 0; left -= 0.008) {
    const h = Math.min(left, 0.008);
    trailSpeed += (120 * (angle - trail) - 5.2 * trailSpeed) * h;
    trail += trailSpeed * h;
  }
  const speaking = mode === 'speaking';
  const smiling = joy > 0;
  level += (loudness() - level) * Math.min(1, dt * 22);
  mouth += ((speaking ? 0.1 + 1.05 * level : smiling ? 1 : 0) - mouth) * Math.min(1, dt * (speaking ? 30 : 16));
  shut += ((smiling ? 1 : 0) - shut) * Math.min(1, dt * 22);
  const blink = ease(0, 0.06, blinkFor) * (1 - ease(0.1, 0.17, blinkFor));
  const breath = Math.sin(clock * 1.9);
  now = {
    tilt: angle + 0.5 * Math.sin(clock * 0.9),
    turn: side,
    up: up + 1.6 * breath - 7 * level - (hop < 0.3 ? 9 * Math.sin((hop / 0.3) * Math.PI) : 0),
    late: clamp(trail - angle, -14, 14),
    quiet: mouth < 0.26,
    mouth: clamp(mouth, 0.42, 1.14),
    shut: Math.max(shut, blink) > 0.5,
    breath,
    wave: wave < 1.4 ? Math.sin(wave * 15) * Math.exp(-wave * 1.6) : 0,
  };
  for (let i = pops.length - 1; i >= 0; i--) if ((pops[i].age += dt) > pops[i].life) pops.splice(i, 1);
}

/** With animations off there is one still pose per call state. */
function stillPose() {
  const angle = { listening: -5, thinking: 6 }[mode] || 0;
  tilt.jump(angle);
  turn.jump(0);
  lift.jump(0);
  trail = angle;
  trailSpeed = 0;
  pops.length = 0;
  const talking = mode === 'speaking';
  now = { tilt: angle, turn: 0, up: 0, late: 0, quiet: !talking, mouth: 0.8, shut: false, breath: 0, wave: 0 };
}

/* ---- the picture on its grid ---- */

const COLS = 54;
const ROWS = 46;
const POINTS = (COLS + 1) * (ROWS + 1);
const SHARE = 9; // numbers kept per point, see weigh()
const place = new Float32Array(POINTS * 2);
const rest = new Float32Array(POINTS * 2);
const share = new Float32Array(POINTS * SHARE);
const corners = new Uint16Array(COLS * ROWS * 6);

const rotate = (x, y, cx, cy, degrees) => {
  const r = (degrees * Math.PI) / 180;
  const c = Math.cos(r);
  const s = Math.sin(r);
  return [cx + (x - cx) * c - (y - cy) * s, cy + (x - cx) * s + (y - cy) * c];
};
/** Where a point lies along and beside the line x0,y0 → x1,y1, both in lengths of that line. */
const along = ([x0, y0, x1, y1], x, y) => {
  const tx = x1 - x0;
  const ty = y1 - y0;
  const size = tx * tx + ty * ty;
  return [((x - x0) * tx + (y - y0) * ty) / size, Math.abs((x - x0) * ty - (y - y0) * tx) / size];
};
const hanging = (line, x, y, wide, end, fade) => {
  const [a, off] = along(line, x, y);
  return ease(-0.05, 0.8, a) * (1 - ease(wide * 0.6, wide, off)) * (1 - ease(end, end + fade, a));
};

/** How much each point follows the head, face, loose hair, bun, tassel, ribbon, hands and shoulders. */
function weigh() {
  for (let j = 0, i = 0; j <= ROWS; j++) for (let k = 0; k <= COLS; k++) { rest[i++] = k / COLS; rest[i++] = j / ROWS; }
  for (let j = 0, i = 0; j < ROWS; j++) for (let k = 0; k < COLS; k++, i += 6) {
    const a = j * (COLS + 1) + k;
    const c = a + COLS + 1;
    corners.set([a, a + 1, c, a + 1, c + 1, c], i);
  }
  const g = GIRL;
  for (let i = 0; i < POINTS; i++) {
    const x = rest[i * 2] * PIC_W;
    const y = rest[i * 2 + 1] * PIC_H;
    let calm = 1;
    for (const [hx, hy, r] of g.still) calm *= ease(r * 0.55, r * 1.25, Math.hypot(x - hx, y - hy));
    const head = (1 - ease(g.chin - 25, g.chin + 95, y)) * calm;
    const dx = (x - g.face[0]) / 210;
    const dy = (y - g.face[1]) / 230;
    const hands = [0, 0];
    g.hands.forEach((line, k) => {
      const [a, off] = along(line, x, y);
      hands[k] = ease(0.1, 0.8, a) * (1 - ease(0.55, 0.85, off)) * (1 - ease(1.6, 2, a));
    });
    share.set([
      head,
      Math.exp(-(dx * dx + dy * dy) * 1.5) * head,
      ease(110, 250, Math.abs(x - g.neck[0])) * ease(g.face[1] - 40, 650, y) * calm,
      1 - ease(g.bun[1] - 70, g.bun[1] + 40, y),
      hanging(g.tassel, x, y, 0.32, 1, 0.12),
      hanging(g.ribbon, x, y, 0.75, 1.1, 0.3),
      hands[0], hands[1],
      ease(g.chin, 660, y),
    ], i * SHARE);
  }
}

function bend() {
  const g = GIRL;
  const p = now;
  const [mx, my, rx, ry] = g.mouth;
  const roll = (g.roll * Math.PI) / 180;
  const mc = Math.cos(roll);
  const ms = Math.sin(roll);
  for (let i = 0; i < POINTS; i++) {
    const o = i * SHARE;
    let x = rest[i * 2] * PIC_W;
    let y = rest[i * 2 + 1] * PIC_H;
    // The painted mouth is open and may become smaller. A closed one is a picture of its own.
    if (!p.quiet) {
      const a = (x - mx) * mc + (y - my) * ms;
      let b = (y - my) * mc - (x - mx) * ms;
      const across = 1 - ease(0.95, 1.7, Math.abs(a) / rx);
      const far = Math.abs(b) / ry;
      if (across > 0 && far < 1.75) {
        b -= (far <= 1 ? b : Math.sign(b) * ry * (1 - ease(1, 1.75, far))) * (1 - p.mouth) * across;
        x = mx + a * mc - b * ms;
        y = my + a * ms + b * mc;
      }
    }
    if (share[o + 4] > 0) [x, y] = rotate(x, y, g.tassel[0], g.tassel[1], (p.late * 2.4 - p.tilt * 0.75) * share[o + 4]);
    if (share[o + 5] > 0) [x, y] = rotate(x, y, g.ribbon[0], g.ribbon[1], (p.late * 1.5 + 3 * Math.sin(clock * 1.6 + y * 0.01)) * share[o + 5]);
    if (share[o + 3] > 0) [x, y] = rotate(x, y, g.bun[0], g.bun[1] + 40, p.late * 0.75 * share[o + 3]);
    for (let k = 0; k < g.hands.length; k++) if (share[o + 6 + k] > 0) {
      [x, y] = rotate(x, y, g.hands[k][0], g.hands[k][1], ((k ? 1 : -1) * (3 * p.breath + 10 * p.wave) + p.late * 0.7) * share[o + 6 + k]);
    }
    x += p.turn * (13 * share[o + 1] - 4 * share[o]);
    const loose = share[o + 2];
    if (loose > 0) {
      x += loose * (p.late * 4.2 + 5 * Math.sin(clock * 1.5 - y * 0.012 + (x < g.neck[0] ? 0 : 2)));
      y -= loose * Math.abs(p.late) * 0.8;
    }
    [x, y] = rotate(x, y, g.neck[0], g.neck[1], p.tilt * share[o]);
    y += p.up * share[o] - (1 - share[o]) * 2.2 * p.breath * (1 - share[o + 8]);
    place[i * 2] = x;
    place[i * 2 + 1] = y;
  }
}

/* ---- screen ---- */

const paperCanvas = document.getElementById('paper');
const girlCanvas = document.getElementById('girl');
const inkCanvas = document.getElementById('ink');
const paper = paperCanvas.getContext('2d');
const ink = inkCanvas.getContext('2d');
const BAND_TOP = -60; // the girl never leaves this band, so only it is redrawn each frame
const BAND = 840;
let width = 0;
let height = 0;
let dots = 1; // canvas pixels per screen pixel
let zoom = 1; // screen pixels per picture pixel
let left = 0;
let top = 0;

function measure() {
  const w = window.innerWidth;
  const h = window.innerHeight;
  if (!w || !h) return false;
  width = w;
  height = h;
  dots = Math.min(2.5, window.devicePixelRatio || 1);
  zoom = Math.min(w / 870, (h * 0.5) / 620);
  left = w / 2 - 432 * zoom;
  top = h * 0.47 - 378 * zoom;
  paperCanvas.width = Math.round(w * dots);
  paperCanvas.height = Math.round(h * dots);
  paperCanvas.style.height = `${h}px`;
  for (const canvas of [girlCanvas, inkCanvas]) {
    canvas.width = Math.round(w * dots);
    canvas.height = Math.round(BAND * zoom * dots);
    canvas.style.top = `${top + BAND_TOP * zoom}px`;
    canvas.style.height = `${BAND * zoom}px`;
  }
  drawnBoil = -1;
  return true;
}

let gl = null;
let program = null;
let textures = null;
let pictures = null;

const loadPicture = name => new Promise((resolve, reject) => {
  const image = new Image();
  image.onload = () => resolve(image);
  image.onerror = () => reject(new Error(`missing ${name}`));
  image.src = `./${name}.webp`;
});

function setUpGl() {
  gl = gl || girlCanvas.getContext('webgl', { alpha: true, premultipliedAlpha: true, antialias: true });
  if (!gl) throw new Error('WebGL is not available');
  const shader = (type, source) => {
    const made = gl.createShader(type);
    gl.shaderSource(made, source);
    gl.compileShader(made);
    return made;
  };
  program = gl.createProgram();
  gl.attachShader(program, shader(gl.VERTEX_SHADER, `attribute vec2 place, rest; uniform vec4 fit; varying vec2 at;
    void main() { at = rest; gl_Position = vec4(place * fit.xy + fit.zw, 0.0, 1.0); }`));
  gl.attachShader(program, shader(gl.FRAGMENT_SHADER, `precision mediump float; varying vec2 at; uniform sampler2D picture; uniform vec3 light;
    void main() { vec4 c = texture2D(picture, at); gl_FragColor = vec4(c.rgb * light, c.a); }`));
  gl.linkProgram(program);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw new Error(`shader: ${gl.getProgramInfoLog(program)}`);
  gl.useProgram(program);
  const attribute = (name, data, usage) => {
    const buffer = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
    gl.bufferData(gl.ARRAY_BUFFER, data, usage);
    const slot = gl.getAttribLocation(program, name);
    gl.enableVertexAttribArray(slot);
    gl.vertexAttribPointer(slot, 2, gl.FLOAT, false, 0, 0);
  };
  attribute('rest', rest, gl.STATIC_DRAW);
  attribute('place', place, gl.DYNAMIC_DRAW); // stays bound: it is refilled each frame
  gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, gl.createBuffer());
  gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, corners, gl.STATIC_DRAW);
  gl.enable(gl.BLEND);
  gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
  gl.clearColor(0, 0, 0, 0);
  gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true);
  textures = pictures.map(image => {
    const texture = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, texture);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, image);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    return texture;
  });
}

function drawGirl() {
  bend();
  const sx = (2 * zoom) / width;
  const sy = -2 / BAND;
  gl.viewport(0, 0, girlCanvas.width, girlCanvas.height);
  gl.uniform4f(gl.getUniformLocation(program, 'fit'), sx, sy, (2 * left) / width - 1, 1 - BAND_TOP * sy);
  const [r, g, b] = night ? GIRL.night.light : [1, 1, 1];
  gl.uniform3f(gl.getUniformLocation(program, 'light'), r, g, b);
  gl.bufferData(gl.ARRAY_BUFFER, place, gl.DYNAMIC_DRAW);
  gl.clear(gl.COLOR_BUFFER_BIT);
  const [open, closedEyes, closedMouth] = textures;
  for (const texture of [open].concat(now.quiet ? closedMouth : [], now.shut ? closedEyes : [])) {
    gl.bindTexture(gl.TEXTURE_2D, texture);
    gl.drawElements(gl.TRIANGLES, corners.length, gl.UNSIGNED_SHORT, 0);
  }
}

/* ---- the drawing around her: it stays put and wobbles as if redrawn by hand ---- */

let drawnBoil = -1;
let boil = 0;
let popsShown = false;
const shake = i => { const v = Math.sin((boil % 3) * 127.1 + i * 311.7) * 43758.5453; return v - Math.floor(v) - 0.5; };

function flower(c, x, y, size, turned, colour, alpha) {
  c.save();
  c.translate(x, y);
  c.rotate(turned);
  c.globalAlpha = alpha;
  c.fillStyle = colour;
  c.beginPath();
  for (let i = 0; i < 5; i++) {
    const a = i * Math.PI * 0.4 - Math.PI / 2;
    const px = Math.cos(a) * size * 0.54;
    const py = Math.sin(a) * size * 0.54;
    c.moveTo(px + size * 0.42, py);
    c.arc(px, py, size * 0.42, 0, 7);
  }
  c.fill();
  c.fillStyle = night ? '#f4e6c4' : '#fff6d8';
  c.beginPath();
  c.arc(0, 0, size * 0.22, 0, 7);
  c.fill();
  c.restore();
}

function hatch(c, x, y, lines, length, gap) {
  c.beginPath();
  for (let i = 0; i < lines; i++) {
    const half = (length / 2) * Math.sin(((i + 1) / (lines + 1)) * Math.PI);
    c.moveTo(x + i * gap - half, y + half);
    c.lineTo(x + i * gap + half, y - half);
  }
  c.stroke();
}

function drawPaper() {
  const c = paper;
  const look = night ? GIRL.night : GIRL.day;
  c.setTransform(dots, 0, 0, dots, 0, 0);
  const wash = c.createLinearGradient(0, 0, 0, height);
  wash.addColorStop(0, look.top);
  wash.addColorStop(1, look.low);
  c.globalAlpha = 1;
  c.fillStyle = wash;
  c.fillRect(0, 0, width, height);
  c.translate(left, top);
  c.scale(zoom, zoom);
  c.lineCap = 'round';
  if (night) {
    // A pale moon keeps the dark outline of her hair readable. It sets behind the pen line.
    const rim = Array.from({ length: 24 }, (_, i) => {
      const r = 338 + shake(i) * 5;
      return [432 + Math.cos((i * Math.PI) / 12) * r, 372 + Math.sin((i * Math.PI) / 12) * r];
    });
    c.save();
    c.beginPath();
    c.moveTo(0, -200);
    c.lineTo(PIC_W, -200);
    c.lineTo(PIC_W, GIRL.cut(PIC_W) + 4);
    c.lineTo(0, GIRL.cut(0) + 4);
    c.clip();
    c.fillStyle = look.moon;
    c.beginPath();
    for (let i = 0; i <= rim.length; i++) {
      const [x, y] = rim[i % rim.length];
      const [x2, y2] = rim[(i + 1) % rim.length];
      if (i) c.quadraticCurveTo(x, y, (x + x2) / 2, (y + y2) / 2);
      else c.moveTo((x + x2) / 2, (y + y2) / 2);
    }
    c.fill();
    c.restore();
  }
  c.strokeStyle = look.flower;
  c.lineWidth = 2.2;
  c.globalAlpha = 0.34;
  hatch(c, 60, 520, 13, 120, 9);
  hatch(c, 730, 440, 14, 120, 9);
  GIRL.flowers.forEach(([x, y, size], i) => flower(c, x + shake(i) * 3, y + shake(i + 9) * 3, size * (1 + shake(i + 5) * 0.07), shake(i + 3) * 0.22 + i, look.flower, 0.85));
  c.fillStyle = look.ink;
  for (const [x, y, dx, dy, n] of [[120, 150, 17, -13, 5], [800, 480, 6, 17, 4], [8, 515, 4, 18, 4]]) {
    for (let i = 0; i < n; i++) {
      c.globalAlpha = 0.75;
      c.beginPath();
      c.arc(x + dx * i + shake(i + x) * 2, y + dy * i, 2.6 + (i % 2), 0, 7);
      c.fill();
    }
  }
}

function drawInk() {
  const c = ink;
  const look = night ? GIRL.night : GIRL.day;
  c.setTransform(dots, 0, 0, dots, 0, 0);
  c.globalAlpha = 1;
  c.clearRect(0, 0, width, BAND * zoom);
  c.translate(left, -BAND_TOP * zoom);
  c.scale(zoom, zoom);
  c.lineCap = 'round';
  // Pen strokes under the bust hide where the picture ends.
  c.strokeStyle = look.ink;
  [[70, 250, 5.5], [214, 420, 4], [395, 640, 6], [590, 745, 4.4], [690, 815, 5.4]].forEach(([a, b, w], i) => {
    c.lineWidth = w;
    c.beginPath();
    c.moveTo(a + shake(i) * 5, GIRL.cut(a) + 3 + shake(i + 2) * 3);
    c.quadraticCurveTo((a + b) / 2, GIRL.cut((a + b) / 2) + 9 + (i % 2) * 5, b + shake(i + 4) * 5, GIRL.cut(b) - 1 + (i % 2) * 6);
    c.stroke();
  });
  c.strokeStyle = look.flower;
  c.lineWidth = 5;
  c.globalAlpha = 0.7;
  [[150, 330], [520, 610]].forEach(([a, b], i) => {
    c.beginPath();
    c.moveTo(a, GIRL.cut(a) + 19 + shake(i + 7) * 3);
    c.lineTo(b, GIRL.cut(b) + 16);
    c.stroke();
  });
  for (const pop of pops) {
    if (pop.age < 0) continue;
    const grown = flick(pop.age);
    const alpha = 1 - ease(0.65, 1, pop.age / pop.life);
    if (pop.kind === 'flower') { flower(c, pop.x, pop.y, pop.size * grown, pop.turn, look.flower, alpha); continue; }
    c.globalAlpha = alpha;
    if (pop.kind === 'dot') {
      c.fillStyle = look.ink;
      c.beginPath();
      c.arc(pop.x, pop.y, Math.max(0, pop.size * grown), 0, 7);
      c.fill();
      continue;
    }
    c.strokeStyle = look.ink;
    c.lineWidth = 5;
    c.beginPath();
    for (let i = 0; i < 3; i++) {
      const a = 0.35 + i * 0.4;
      const dx = pop.side * Math.cos(a) * 46 * grown;
      const dy = -Math.sin(a) * 46 * grown;
      c.moveTo(pop.x + dx * 0.45, pop.y + dy * 0.45);
      c.lineTo(pop.x + dx, pop.y + dy);
    }
    c.stroke();
  }
}

function draw() {
  if (!textures || !width) return;
  boil = reduced ? 0 : Math.floor(clock * 2.6);
  const redrawn = boil !== drawnBoil;
  if (redrawn) drawPaper();
  if (redrawn || pops.length || popsShown) drawInk();
  popsShown = pops.length > 0;
  drawnBoil = boil;
  drawGirl();
}

/* ---- running ---- */

let frame = 0;
let last = 0;

function tick(time) {
  frame = requestAnimationFrame(tick);
  // Half the frames are enough while she only breathes, and 60 a second always are.
  const settled = mode !== 'speaking' && !pops.length && Math.abs(tilt.speed) + Math.abs(lift.speed) < 2 && Math.abs(trailSpeed) < 4 && wave > 1.4 && blinkFor > 0.2;
  const gone = time - last;
  if (gone < (settled ? 30 : 14)) return;
  last = time;
  step(Math.min(0.04, gone / 1000));
  draw();
}

function run() {
  cancelAnimationFrame(frame);
  if (!textures) return;
  if (reduced) {
    stillPose();
    drawnBoil = -1;
    draw();
  } else if (paused) {
    if (!now) step(0.016);
    draw();
  } else {
    last = performance.now();
    frame = requestAnimationFrame(tick);
  }
}

function setMode(wanted) {
  const same = wanted === mode;
  mode = wanted;
  if (same) return;
  // Being tapped cuts her off mid-sentence: let that reaction finish before the new state's own poses.
  if (clock - pokedAt > 1.1) { queue = []; next = 0; joy = 0; }
}

window.addEventListener('message', event => {
  let message;
  try { message = typeof event.data === 'string' ? JSON.parse(event.data) : event.data; } catch (_) { return; }
  if (!message || typeof message !== 'object') return;
  if (message.type === 'pushAudioLevel') {
    if (Number.isFinite(message.level)) { heard = clamp(message.level); heardAt = clock; }
    return;
  }
  if (message.type === 'interrupt') {
    if (!reduced && !paused) poke();
    return;
  }
  if (message.type === 'setCallState') setMode({ interrupted: 'listening' }[message.mode] || message.mode);
  else if (message.type === 'setBackgroundMode') { night = message.mode !== 'daylight'; drawnBoil = -1; }
  else if (message.type === 'setPaused') paused = Boolean(message.paused);
  else if (message.type === 'setReducedMotion') reduced = Boolean(message.enabled);
  else return;
  run();
  sendState();
});

window.addEventListener('resize', () => { if (measure() && textures) { if (!now) step(0.016); draw(); } });

girlCanvas.addEventListener('webglcontextlost', event => {
  event.preventDefault();
  cancelAnimationFrame(frame);
  textures = null;
  sendError('WEBGL_CONTEXT_LOST', 'context lost', true);
});
girlCanvas.addEventListener('webglcontextrestored', () => {
  try { setUpGl(); run(); sendReady(); } catch (error) { sendError('WEBGL_RESTORE_FAILED', error, false); }
});

(async () => {
  try {
    weigh();
    pictures = await Promise.all([who, `${who}_closed`, `${who}_quiet`].map(loadPicture));
    setUpGl();
    measure();
    step(0.016);
    draw();
    run();
    sendReady();
  } catch (error) {
    sendError('BOOT_FAILED', error, false);
  }
})();
