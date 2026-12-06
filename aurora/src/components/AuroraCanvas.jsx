import React, { useEffect, useRef } from 'react';

const LIGHT_STOPS = ['#38BDF8', '#4285F4', '#8B5CF6', '#EC799A', '#4FD1E8'];
const DARK_STOPS = ['#1E88E5', '#4285F4', '#7E57C2', '#D96570', '#3CD3DC'];

const MAX_STOPS = 5;
const MAX_LAYERS = 3;
const INTRO_SECONDS = 2.1;

const VERTEX = `#version 300 es
in vec2 aPosition;
void main() {
  gl_Position = vec4(aPosition, 0.0, 1.0);
}`;

const FRAGMENT = `#version 300 es
precision highp float;
precision highp int;
uniform vec2 uResolution;
uniform float uTime;
uniform float uReveal;
uniform vec3 uStops[${MAX_STOPS}];
uniform int uStopCount;
uniform float uAmplitude;
uniform float uBlend;
uniform float uHeight;
uniform float uScale;
uniform float uGlow;
uniform float uBrightness;
uniform int uLayers;
uniform float uOpacity;
uniform float uLightMode;
out vec4 outColor;

vec3 permute(vec3 x) {
  return mod(((x * 34.0) + 1.0) * x, 289.0);
}

float snoise(vec2 v) {
  const vec4 C = vec4(0.211324865405187, 0.366025403784439, -0.577350269189626, 0.024390243902439);
  vec2 i = floor(v + dot(v, C.yy));
  vec2 x0 = v - i + dot(i, C.xx);
  vec2 i1 = (x0.x > x0.y) ? vec2(1.0, 0.0) : vec2(0.0, 1.0);
  vec4 x12 = x0.xyxy + C.xxzz;
  x12.xy -= i1;
  i = mod(i, 289.0);
  vec3 p = permute(permute(i.y + vec3(0.0, i1.y, 1.0)) + i.x + vec3(0.0, i1.x, 1.0));
  vec3 m = max(0.5 - vec3(dot(x0, x0), dot(x12.xy, x12.xy), dot(x12.zw, x12.zw)), 0.0);
  m = m * m;
  m = m * m;
  vec3 x = 2.0 * fract(p * C.www) - 1.0;
  vec3 h = abs(x) - 0.5;
  vec3 ox = floor(x + 0.5);
  vec3 a0 = x - ox;
  m *= 1.79284291400159 - 0.85373472095314 * (a0 * a0 + h * h);
  vec3 g;
  g.x = a0.x * x0.x + h.x * x0.y;
  g.yz = a0.yz * x12.xz + h.yz * x12.yw;
  return 130.0 * dot(m, g);
}

float smootherstep(float edge0, float edge1, float x) {
  float t = clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
  return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
}

vec3 oklabToLinear(vec3 c) {
  float l = c.x + 0.3963377774 * c.y + 0.2158037573 * c.z;
  float m = c.x - 0.1055613458 * c.y - 0.0638541728 * c.z;
  float s = c.x - 0.0894841775 * c.y - 1.2914855480 * c.z;
  l = l * l * l;
  m = m * m * m;
  s = s * s * s;
  return vec3(
    4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
    -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
    -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
  );
}

vec3 toSrgb(vec3 c) {
  c = clamp(c, 0.0, 1.0);
  return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}

vec3 ramp(float t) {
  float x = clamp(t, 0.0, 1.0) * float(uStopCount - 1);
  int i = int(min(floor(x), float(uStopCount - 2)));
  float f = x - float(i);
  f = f * f * (3.0 - 2.0 * f);
  vec3 lch = mix(uStops[i], uStops[i + 1], f);
  lch.x = mix(lch.x, min(lch.x, 0.72), uLightMode);
  return toSrgb(oklabToLinear(vec3(lch.x, lch.y * cos(lch.z), lch.y * sin(lch.z))));
}

float hash(vec2 p) {
  p = fract(p * vec2(123.34, 456.21));
  p += dot(p, p + 45.32);
  return fract(p.x * p.y);
}

void main() {
  vec2 frag = gl_FragCoord.xy;
  float y = 1.0 - frag.y / uResolution.y;
  float u = frag.x / uResolution.x;
  float X = (frag.x - uResolution.x * 0.5) / max(1.0, uResolution.y);
  float t = uTime;

  vec3 glow = vec3(0.0);
  float cover = 0.0;
  for (int k = 0; k < ${MAX_LAYERS}; k++) {
    if (k >= uLayers) break;
    float layer = float(k);
    float seed = layer * 13.7;
    float pace = t * (1.0 - layer * 0.18);
    float warp = snoise(vec2(X * 0.45 * uScale + pace * 0.02 + seed, pace * 0.05 + seed));
    float wave = snoise(vec2(X * 0.75 * uScale + warp * 0.35 - pace * 0.03 + seed, pace * 0.07 - seed)) * 0.72
      + snoise(vec2(X * 1.6 * uScale + warp * 0.5 + pace * 0.04 - seed, pace * 0.1 + seed * 0.5)) * 0.28;
    float hem = uHeight + layer * 0.07 + wave * 0.15 * uAmplitude;
    hem = mix(-0.28, hem, uReveal);

    float soft = (0.04 + uBlend * 0.16) * (1.0 + layer * 0.9);
    float rise = hem - y;
    float low = -soft - uGlow * 0.14;
    float high = 0.26 + soft * 0.6;
    float body = pow(smootherstep(low, high, rise), 1.5 + uGlow * 0.6);
    float lobes = 0.86 + 0.14 * snoise(vec2(X * 0.9 * uScale - pace * 0.025 + seed, y * 0.3 + pace * 0.04));
    float alpha = body * lobes * (layer < 0.5 ? 1.0 : 0.32 / layer);
    vec3 tint = ramp(u + 0.05 * sin(pace * 0.08 + layer * 2.3) + layer * 0.1 + max(rise, 0.0) * 0.05);
    glow = 1.0 - (1.0 - glow) * (1.0 - tint * alpha);
    cover = 1.0 - (1.0 - cover) * (1.0 - alpha);
  }

  float fade = smootherstep(0.0, 0.72, uReveal) * uOpacity;
  float strength = clamp(uBrightness, 0.0, 2.0);
  glow *= fade * min(strength, 1.0);
  cover *= fade * min(strength, 1.0);
  glow = 1.0 - pow(1.0 - glow, vec3(max(strength, 1.0)));
  float dither = (hash(frag) - 0.5) / 255.0;

  if (uLightMode > 0.5) {
    vec3 tint = cover > 0.0001 ? glow / cover : vec3(0.0);
    cover *= smootherstep(0.0, 0.25, cover);
    float alpha = cover * 0.65;
    outColor = vec4(tint * alpha + dither, clamp(alpha + dither, 0.0, 1.0));
    return;
  }
  outColor = vec4(glow + dither, clamp(cover + dither, 0.0, 1.0));
}`;

const hexToRgb = hex => {
  const clean = hex.replace('#', '');
  const n = parseInt(clean, 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255].map(v => v / 255);
};

const toOklch = rgb => {
  const [r, g, b] = rgb.map(c => (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4)));
  const l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
  const m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
  const s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
  const lab = [
    0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s,
    1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s,
    0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s,
  ];
  return [lab[0], Math.hypot(lab[1], lab[2]), Math.atan2(lab[2], lab[1])];
};

const unwrapHues = stops => {
  let prev = stops[0]?.[2] ?? 0;
  return stops.map(stop => {
    let h = stop[1] > 0.02 ? stop[2] : prev;
    while (h - prev > Math.PI) h -= Math.PI * 2;
    while (h - prev < -Math.PI) h += Math.PI * 2;
    prev = h;
    return [stop[0], stop[1], h];
  });
};

function drawAuroraRibbonFallback(ctx, w, h, night, quiet, t, reveal) {
  ctx.clearRect(0, 0, w, h);
  const stops = night ? DARK_STOPS : LIGHT_STOPS;
  const baseAlpha = (night ? (quiet ? 0.34 : 0.52) : quiet ? 0.26 : 0.40) * Math.min(1, reveal * 1.15);
  const layers = night ? 3 : 2;
  const targetHeight = night ? (quiet ? 0.42 : 0.52) : quiet ? 0.38 : 0.48;

  for (let layer = 0; layer < layers; layer++) {
    const baseDepth = h * targetHeight * (0.68 + layer * 0.18) * reveal;
    if (baseDepth <= 2) continue;

    ctx.save();
    ctx.beginPath();
    ctx.moveTo(0, 0);
    const steps = 28;
    for (let i = 0; i <= steps; i++) {
      const frac = i / steps;
      const x = frac * w;
      const wave =
        Math.sin(frac * 5.2 + t * (0.48 - layer * 0.08) + layer * 1.9) * (h * 0.055) +
        Math.cos(frac * 9.5 - t * 0.36 + layer * 2.7) * (h * 0.028);
      ctx.lineTo(x, Math.max(8, baseDepth + wave));
    }
    ctx.lineTo(w, 0);
    ctx.closePath();

    const grad = ctx.createLinearGradient(0, 0, w * 0.9, baseDepth * 1.15);
    const layerAlpha = baseAlpha * (layer === 0 ? 1 : 0.55 / layer);
    const toRgba = (hex, a) => {
      const [r, g, b] = hexToRgb(hex).map(c => Math.round(c * 255));
      return `rgba(${r}, ${g}, ${b}, ${a.toFixed(3)})`;
    };
    grad.addColorStop(0, toRgba(stops[layer % stops.length], layerAlpha));
    grad.addColorStop(0.45, toRgba(stops[(layer + 1) % stops.length], layerAlpha * 0.85));
    grad.addColorStop(0.8, toRgba(stops[(layer + 2) % stops.length], layerAlpha * 0.35));
    grad.addColorStop(1, 'rgba(0,0,0,0)');
    ctx.fillStyle = grad;
    ctx.fill();
    ctx.restore();
  }
}

export default function AuroraCanvas({ night = false, quiet = false, still = false }) {
  const canvasRef = useRef(null);
  const cfgRef = useRef({ night, quiet, still });
  cfgRef.current = { night, quiet, still };
  const revealElapsedRef = useRef(still ? INTRO_SECONDS : 0);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return undefined;

    let raf = 0;
    let clock = 0;
    let last = 0;
    let disposed = false;

    const systemReduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
    if (cfgRef.current.still || systemReduced) {
      revealElapsedRef.current = INTRO_SECONDS;
    }

    const computeReveal = () => {
      if (cfgRef.current.still || systemReduced) return 1;
      const p = Math.min(1, revealElapsedRef.current / INTRO_SECONDS);
      return 1 - Math.pow(1 - p, 3);
    };

    let gl = null;
    try {
      gl = canvas.getContext('webgl2', {
        alpha: true,
        premultipliedAlpha: true,
        antialias: false,
        depth: false,
        stencil: false,
      });
    } catch {
      gl = null;
    }

    if (gl) {
      const compile = (type, src) => {
        const s = gl.createShader(type);
        if (!s) return null;
        gl.shaderSource(s, src);
        gl.compileShader(s);
        if (gl.getShaderParameter(s, gl.COMPILE_STATUS)) return s;
        gl.deleteShader(s);
        return null;
      };
      const vs = compile(gl.VERTEX_SHADER, VERTEX);
      const fs = compile(gl.FRAGMENT_SHADER, FRAGMENT);
      const prog = gl.createProgram();
      if (vs && fs && prog) {
        gl.attachShader(prog, vs);
        gl.attachShader(prog, fs);
        gl.bindAttribLocation(prog, 0, 'aPosition');
        gl.linkProgram(prog);
        gl.deleteShader(vs);
        gl.deleteShader(fs);
        if (gl.getProgramParameter(prog, gl.LINK_STATUS)) {
          const u = {};
          const count = gl.getProgramParameter(prog, gl.ACTIVE_UNIFORMS);
          for (let i = 0; i < count; i++) {
            const info = gl.getActiveUniform(prog, i);
            if (info) u[info.name.replace('[0]', '')] = gl.getUniformLocation(prog, info.name);
          }
          const buf = gl.createBuffer();
          const vao = gl.createVertexArray();
          gl.bindVertexArray(vao);
          gl.bindBuffer(gl.ARRAY_BUFFER, buf);
          gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
          gl.enableVertexAttribArray(0);
          gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
          const palette = new Float32Array(MAX_STOPS * 3);

          const resize = () => {
            const dpr = Math.min(window.devicePixelRatio || 1, 2);
            const w = Math.max(1, canvas.clientWidth || window.innerWidth || 360);
            const h = Math.max(1, canvas.clientHeight || window.innerHeight || 720);
            canvas.width = Math.round(w * dpr);
            canvas.height = Math.round(h * dpr);
          };

          const drawGl = () => {
            const s = cfgRef.current;
            const stops = s.night ? DARK_STOPS : LIGHT_STOPS;
            unwrapHues(stops.map(c => toOklch(hexToRgb(c)))).forEach((v, i) => palette.set(v, i * 3));
            gl.viewport(0, 0, canvas.width, canvas.height);
            gl.useProgram(prog);
            gl.bindVertexArray(vao);
            gl.uniform2f(u.uResolution, canvas.width, canvas.height);
            gl.uniform1f(u.uTime, clock);
            gl.uniform1f(u.uReveal, computeReveal());
            gl.uniform3fv(u.uStops, palette);
            gl.uniform1i(u.uStopCount, stops.length);
            gl.uniform1f(u.uAmplitude, s.night ? 1.15 : 1.05);
            gl.uniform1f(u.uBlend, s.night ? 0.72 : 0.78);
            gl.uniform1f(u.uHeight, s.night ? (s.quiet ? 0.44 : 0.54) : s.quiet ? 0.42 : 0.50);
            gl.uniform1f(u.uScale, s.night ? 0.95 : 0.90);
            gl.uniform1f(u.uGlow, s.night ? (s.quiet ? 0.68 : 0.86) : s.quiet ? 0.58 : 0.76);
            gl.uniform1f(u.uBrightness, s.night ? 1.06 : 0.94);
            gl.uniform1i(u.uLayers, s.night ? 3 : 2);
            gl.uniform1f(u.uOpacity, s.night ? (s.quiet ? 0.74 : 0.96) : s.quiet ? 0.46 : 0.70);
            gl.uniform1f(u.uLightMode, s.night ? 0 : 1);
            gl.drawArrays(gl.TRIANGLES, 0, 3);
          };

          const tick = now => {
            if (disposed) return;
            const s = cfgRef.current;
            const dt = last ? Math.min(0.05, Math.max(0.001, (now - last) / 1000)) : 1 / 60;
            last = now;
            if (!s.still && !systemReduced) {
              clock += dt * (s.quiet ? 0.42 : 0.58);
              revealElapsedRef.current = Math.min(INTRO_SECONDS, revealElapsedRef.current + dt);
            }
            drawGl();
            if (!s.still && !systemReduced && !document.hidden) {
              raf = requestAnimationFrame(tick);
            }
          };

          resize();
          drawGl();
          if (!cfgRef.current.still && !systemReduced) {
            raf = requestAnimationFrame(tick);
          }
          window.addEventListener('resize', resize);
          return () => {
            disposed = true;
            cancelAnimationFrame(raf);
            window.removeEventListener('resize', resize);
            gl.deleteProgram(prog);
            gl.deleteBuffer(buf);
            gl.deleteVertexArray(vao);
          };
        }
      }
    }

    // Canvas 2D northern-lights curtain fallback (keeps smooth opening sweep & wave flow)
    let ctx2d = null;
    try {
      ctx2d = canvas.getContext('2d');
    } catch {
      ctx2d = null;
    }
    if (!ctx2d) return undefined;

    const resize2d = () => {
      const w = Math.max(1, canvas.clientWidth || window.innerWidth || 360);
      const h = Math.max(1, canvas.clientHeight || window.innerHeight || 720);
      canvas.width = w;
      canvas.height = h;
    };

    const tick2d = now => {
      if (disposed) return;
      const s = cfgRef.current;
      const dt = last ? Math.min(0.05, Math.max(0.001, (now - last) / 1000)) : 1 / 60;
      last = now;
      if (!s.still && !systemReduced) {
        clock += dt;
        revealElapsedRef.current = Math.min(INTRO_SECONDS, revealElapsedRef.current + dt);
      }
      drawAuroraRibbonFallback(ctx2d, canvas.width, canvas.height, s.night, s.quiet, clock, computeReveal());
      if (!s.still && !systemReduced && !document.hidden) {
        raf = requestAnimationFrame(tick2d);
      }
    };

    resize2d();
    drawAuroraRibbonFallback(ctx2d, canvas.width, canvas.height, cfgRef.current.night, cfgRef.current.quiet, 0, computeReveal());
    if (!cfgRef.current.still && !systemReduced) {
      raf = requestAnimationFrame(tick2d);
    }
    window.addEventListener('resize', resize2d);
    return () => {
      disposed = true;
      cancelAnimationFrame(raf);
      window.removeEventListener('resize', resize2d);
    };
  }, [night, quiet, still]);

  return (
    <div
      className="pointer-events-none fixed inset-0 z-0 overflow-hidden"
      aria-hidden="true"
      data-aurora-theme={night ? 'dark' : 'light'}
      data-aurora-quiet={quiet ? 'true' : 'false'}
      data-aurora-intro={still ? 'false' : 'true'}
    >
      <canvas ref={canvasRef} className="block h-full w-full" />
    </div>
  );
}
