import React, { useEffect, useRef } from 'react';

const PHASE_PERIOD_MS = 6087;
const MORPH_HALF_MS = 5174;
const INTRO_SECONDS = 1.65;

const DARK_BASE = [0, 0, 0];
const DARK_LEFT_A = [0x27 / 255, 0x42 / 255, 0x9a / 255];
const DARK_LEFT_B = [0x8e / 255, 0x7b / 255, 0x24 / 255];
const DARK_CROWN_A = [0x35 / 255, 0x59 / 255, 0xc2 / 255];
const DARK_CROWN_B = [0xff / 255, 0x00 / 255, 0xff / 255];
const DARK_RIGHT_A = [0x1d / 255, 0x33 / 255, 0x6b / 255];
const DARK_RIGHT_B = [0x33 / 255, 0x59 / 255, 0x22 / 255];

const LIGHT_BASE_TOP = [0xee / 255, 0xf3 / 255, 0xfa / 255];
const LIGHT_BASE_BOT = [0xe8 / 255, 0xed / 255, 0xf6 / 255];
const LIGHT_LEFT_A = [0xf5 / 255, 0xb8 / 255, 0x82 / 255];
const LIGHT_LEFT_B = [0xf3 / 255, 0xc8 / 255, 0x98 / 255];
const LIGHT_CROWN_A = [0x76 / 255, 0xa2 / 255, 0xff / 255];
const LIGHT_CROWN_B = [0xd6 / 255, 0x9e / 255, 0xf0 / 255];
const LIGHT_RIGHT_A = [0x6e / 255, 0xb8 / 255, 0xf8 / 255];
const LIGHT_RIGHT_B = [0x82 / 255, 0xcc / 255, 0xe8 / 255];

const fvec = arr => `vec3(${arr.map(n => Number(n).toFixed(5)).join(', ')})`;

const VERTEX = `#version 300 es
in vec2 aPosition;
void main() {
  gl_Position = vec4(aPosition, 0.0, 1.0);
}`;

const FRAGMENT = `#version 300 es
precision highp float;
uniform vec2 uResolution;
uniform float uPhase;
uniform float uMorph;
uniform float uReveal;
uniform float uIntensity;
uniform float uLightMode;
out vec4 outColor;

float hash(vec2 p) {
  p = fract(p * vec2(123.34, 456.21));
  p += dot(p, p + 45.32);
  return fract(p.x * p.y);
}

float stopAlpha(float d, float midStop, float midAlpha) {
  if (d >= 1.0) return 0.0;
  float x = clamp(d, 0.0, 1.0);
  if (x < midStop) {
    float t = smoothstep(0.0, midStop, x);
    return mix(1.0, midAlpha, t);
  }
  float t = smoothstep(midStop, 1.0, x);
  return midAlpha * pow(1.0 - t, 1.65);
}

vec3 screenBlend(vec3 dst, vec3 src, float a) {
  vec3 eff = src * clamp(a, 0.0, 1.0);
  return 1.0 - (1.0 - dst) * (1.0 - eff);
}

void main() {
  vec2 frag = gl_FragCoord.xy;
  float w = max(1.0, uResolution.x);
  float h = max(1.0, uResolution.y);
  float u = frag.x / w;
  float y = 1.0 - frag.y / h;
  vec2 px = vec2(frag.x, y * h);

  if (uLightMode < 0.5) {
    vec3 leftCol = mix(${fvec(DARK_LEFT_A)}, ${fvec(DARK_LEFT_B)}, uMorph);
    vec3 crownCol = mix(${fvec(DARK_CROWN_A)}, ${fvec(DARK_CROWN_B)}, uMorph);
    vec3 rightCol = mix(${fvec(DARK_RIGHT_A)}, ${fvec(DARK_RIGHT_B)}, uMorph);

    vec2 crownCenter = vec2(
      w * (0.50 + 0.08 * sin(uPhase)),
      h * (0.04 + 0.03 * cos(uPhase * 0.85))
    );
    vec2 leftCenter = vec2(
      w * (0.10 + 0.06 * cos(uPhase + 0.8)),
      h * (0.14 + 0.04 * sin(uPhase + 1.1))
    );
    vec2 rightCenter = vec2(
      w * (0.90 + 0.06 * sin(uPhase + 2.4)),
      h * (0.13 + 0.04 * cos(uPhase + 2.0))
    );

    float dCrown = length(px - crownCenter) / (w * 0.86);
    float dLeft = length(px - leftCenter) / (w * 0.72);
    float dRight = length(px - rightCenter) / (w * 0.69);

    float aCrown = stopAlpha(dCrown, 0.45, 0.52 / 0.90) * 0.90;
    float aLeft = stopAlpha(dLeft, 0.48, 0.45 / 0.85) * 0.85;
    float aRight = stopAlpha(dRight, 0.48, 0.42 / 0.82) * 0.82;

    vec3 col = vec3(0.0);
    col = screenBlend(col, crownCol, aCrown * uIntensity);
    col = screenBlend(col, leftCol, aLeft * uIntensity);
    col = screenBlend(col, rightCol, aRight * uIntensity);

    // Seamless vertical OLED #000000 melt below y = 35% -> 62% (0.92) -> 75% (1.0)
    float maskAlpha = 0.0;
    if (y > 0.35) {
      if (y < 0.62) {
        maskAlpha = 0.92 * smoothstep(0.35, 0.62, y);
      } else {
        maskAlpha = mix(0.92, 1.0, smoothstep(0.62, 0.75, y));
      }
    }
    col *= (1.0 - maskAlpha) * uReveal;
    float dither = (hash(frag) - 0.5) / 255.0;
    outColor = vec4(clamp(col + dither, 0.0, 1.0), 1.0);
    return;
  }

  // Light Mode: crisp studio silver-pearl canvas with warm apricot-peach & sky-cobalt morphing mist
  vec3 baseCol = mix(
    ${fvec(LIGHT_BASE_TOP)},
    ${fvec(LIGHT_BASE_BOT)},
    smoothstep(0.0, 1.0, y * 0.85 + u * 0.15)
  );
  vec3 lCol = mix(${fvec(LIGHT_LEFT_A)}, ${fvec(LIGHT_LEFT_B)}, uMorph);
  vec3 cCol = mix(${fvec(LIGHT_CROWN_A)}, ${fvec(LIGHT_CROWN_B)}, uMorph);
  vec3 rCol = mix(${fvec(LIGHT_RIGHT_A)}, ${fvec(LIGHT_RIGHT_B)}, uMorph);

  vec2 lCenter = vec2(
    w * (0.20 + 0.07 * cos(uPhase + 0.7)),
    h * (0.28 + 0.04 * sin(uPhase + 1.0))
  );
  vec2 cCenter = vec2(
    w * (0.54 + 0.08 * sin(uPhase)),
    h * (0.14 + 0.04 * cos(uPhase * 0.85))
  );
  vec2 rCenter = vec2(
    w * (0.86 + 0.06 * sin(uPhase + 2.2)),
    h * (0.34 + 0.04 * cos(uPhase + 1.8))
  );

  float al = stopAlpha(length(px - lCenter) / (w * 0.86), 0.48, 0.50) * 0.60;
  float ac = stopAlpha(length(px - cCenter) / (w * 0.88), 0.45, 0.48) * 0.56;
  float ar = stopAlpha(length(px - rCenter) / (w * 0.82), 0.48, 0.46) * 0.54;

  float lightMask = 1.0;
  if (y > 0.56) {
    lightMask = 1.0 - 0.86 * smoothstep(0.56, 0.92, y);
  }
  float scale = uReveal * uIntensity * lightMask;

  vec3 col = baseCol;
  col = mix(col, lCol, al * scale);
  col = mix(col, cCol, ac * scale);
  col = mix(col, rCol, ar * scale);
  float dither = (hash(frag) - 0.5) / 255.0;
  outColor = vec4(clamp(col + dither, 0.0, 1.0), 1.0);
}`;

const lerpVal = (a, b, t) => a + (b - a) * t;
const lerpRgb = (a, b, t) => [
  Math.round(lerpVal(a[0], b[0], t) * 255),
  Math.round(lerpVal(a[1], b[1], t) * 255),
  Math.round(lerpVal(a[2], b[2], t) * 255),
];
const rgba = (rgb, a) => `rgba(${rgb[0]}, ${rgb[1]}, ${rgb[2]}, ${a.toFixed(3)})`;

// Smooth ease-in-out ping-pong in [0, 1] matching Compose FastOutSlowIn Reverse repeat
function computeMorph(elapsedMs) {
  const half = MORPH_HALF_MS;
  const cycle = elapsedMs % (half * 2);
  const linear = cycle <= half ? cycle / half : 2 - cycle / half;
  return linear * linear * (3 - 2 * linear);
}

function drawCanopy2D(ctx, w, h, night, quiet, elapsedMs, reveal) {
  const phase = ((elapsedMs % PHASE_PERIOD_MS) / PHASE_PERIOD_MS) * Math.PI * 2;
  const morph = computeMorph(elapsedMs);
  const intensity = (quiet ? 0.68 : 1.0) * Math.min(1, reveal);

  ctx.save();
  if (night) {
    ctx.fillStyle = '#000000';
    ctx.fillRect(0, 0, w, h);
    ctx.globalCompositeOperation = 'screen';

    const lobes = [
      {
        cx: w * (0.50 + 0.08 * Math.sin(phase)),
        cy: h * (0.04 + 0.03 * Math.cos(phase * 0.85)),
        r: w * 0.86,
        col: lerpRgb(DARK_CROWN_A, DARK_CROWN_B, morph),
        a0: 0.9 * intensity,
        aMid: 0.52 * intensity,
        midStop: 0.45,
      },
      {
        cx: w * (0.10 + 0.06 * Math.cos(phase + 0.8)),
        cy: h * (0.14 + 0.04 * Math.sin(phase + 1.1)),
        r: w * 0.72,
        col: lerpRgb(DARK_LEFT_A, DARK_LEFT_B, morph),
        a0: 0.85 * intensity,
        aMid: 0.45 * intensity,
        midStop: 0.48,
      },
      {
        cx: w * (0.90 + 0.06 * Math.sin(phase + 2.4)),
        cy: h * (0.13 + 0.04 * Math.cos(phase + 2.0)),
        r: w * 0.69,
        col: lerpRgb(DARK_RIGHT_A, DARK_RIGHT_B, morph),
        a0: 0.82 * intensity,
        aMid: 0.42 * intensity,
        midStop: 0.48,
      },
    ];

    for (const lobe of lobes) {
      const grad = ctx.createRadialGradient(lobe.cx, lobe.cy, 0, lobe.cx, lobe.cy, lobe.r);
      grad.addColorStop(0, rgba(lobe.col, lobe.a0));
      grad.addColorStop(lobe.midStop, rgba(lobe.col, lobe.aMid));
      grad.addColorStop(0.78, rgba(lobe.col, lobe.aMid * 0.24));
      grad.addColorStop(1, 'rgba(0,0,0,0)');
      ctx.fillStyle = grad;
      ctx.fillRect(0, 0, w, h);
    }

    ctx.globalCompositeOperation = 'source-over';
    const mask = ctx.createLinearGradient(0, 0, 0, h);
    mask.addColorStop(0, 'rgba(0,0,0,0)');
    mask.addColorStop(0.35, 'rgba(0,0,0,0)');
    mask.addColorStop(0.62, 'rgba(0,0,0,0.92)');
    mask.addColorStop(0.75, 'rgba(0,0,0,1)');
    mask.addColorStop(1, 'rgba(0,0,0,1)');
    ctx.fillStyle = mask;
    ctx.fillRect(0, 0, w, h);
  } else {
    const bg = ctx.createLinearGradient(0, 0, w * 0.2, h);
    bg.addColorStop(0, '#eef3fa');
    bg.addColorStop(1, '#e8edf6');
    ctx.fillStyle = bg;
    ctx.fillRect(0, 0, w, h);

    const lobes = [
      {
        cx: w * (0.20 + 0.07 * Math.cos(phase + 0.7)),
        cy: h * (0.28 + 0.04 * Math.sin(phase + 1.0)),
        r: w * 0.82,
        col: lerpRgb(LIGHT_LEFT_A, LIGHT_LEFT_B, morph),
        a0: 0.52 * intensity,
        aMid: 0.26 * intensity,
        midStop: 0.48,
      },
      {
        cx: w * (0.54 + 0.08 * Math.sin(phase)),
        cy: h * (0.14 + 0.04 * Math.cos(phase * 0.85)),
        r: w * 0.88,
        col: lerpRgb(LIGHT_CROWN_A, LIGHT_CROWN_B, morph),
        a0: 0.48 * intensity,
        aMid: 0.24 * intensity,
        midStop: 0.45,
      },
      {
        cx: w * (0.86 + 0.06 * Math.sin(phase + 2.2)),
        cy: h * (0.34 + 0.04 * Math.cos(phase + 1.8)),
        r: w * 0.78,
        col: lerpRgb(LIGHT_RIGHT_A, LIGHT_RIGHT_B, morph),
        a0: 0.46 * intensity,
        aMid: 0.22 * intensity,
        midStop: 0.48,
      },
    ];

    for (const lobe of lobes) {
      const grad = ctx.createRadialGradient(lobe.cx, lobe.cy, 0, lobe.cx, lobe.cy, lobe.r);
      grad.addColorStop(0, rgba(lobe.col, lobe.a0));
      grad.addColorStop(lobe.midStop, rgba(lobe.col, lobe.aMid));
      grad.addColorStop(1, 'rgba(238,242,247,0)');
      ctx.fillStyle = grad;
      ctx.fillRect(0, 0, w, h);
    }

    const melt = ctx.createLinearGradient(0, 0, 0, h);
    melt.addColorStop(0, 'rgba(238,243,250,0)');
    melt.addColorStop(0.50, 'rgba(238,243,250,0)');
    melt.addColorStop(0.86, 'rgba(232,237,246,0.88)');
    melt.addColorStop(1, 'rgba(232,237,246,0.96)');
    ctx.fillStyle = melt;
    ctx.fillRect(0, 0, w, h);
  }
  ctx.restore();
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
    let elapsedMs = still ? 1400 : 0;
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
        alpha: false,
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
          const u = {
            uResolution: gl.getUniformLocation(prog, 'uResolution'),
            uPhase: gl.getUniformLocation(prog, 'uPhase'),
            uMorph: gl.getUniformLocation(prog, 'uMorph'),
            uReveal: gl.getUniformLocation(prog, 'uReveal'),
            uIntensity: gl.getUniformLocation(prog, 'uIntensity'),
            uLightMode: gl.getUniformLocation(prog, 'uLightMode'),
          };
          const buf = gl.createBuffer();
          const vao = gl.createVertexArray();
          gl.bindVertexArray(vao);
          gl.bindBuffer(gl.ARRAY_BUFFER, buf);
          gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
          gl.enableVertexAttribArray(0);
          gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);

          const resize = () => {
            const dpr = Math.min(window.devicePixelRatio || 1, 2);
            const w = Math.max(1, canvas.clientWidth || window.innerWidth || 360);
            const h = Math.max(1, canvas.clientHeight || window.innerHeight || 720);
            canvas.width = Math.round(w * dpr);
            canvas.height = Math.round(h * dpr);
          };

          const drawGl = () => {
            const s = cfgRef.current;
            const phase = ((elapsedMs % PHASE_PERIOD_MS) / PHASE_PERIOD_MS) * Math.PI * 2;
            const morph = computeMorph(elapsedMs);
            gl.viewport(0, 0, canvas.width, canvas.height);
            gl.useProgram(prog);
            gl.bindVertexArray(vao);
            gl.uniform2f(u.uResolution, canvas.width, canvas.height);
            gl.uniform1f(u.uPhase, phase);
            gl.uniform1f(u.uMorph, morph);
            gl.uniform1f(u.uReveal, computeReveal());
            gl.uniform1f(u.uIntensity, s.quiet ? 0.68 : 1.0);
            gl.uniform1f(u.uLightMode, s.night ? 0 : 1);
            gl.drawArrays(gl.TRIANGLES, 0, 3);
          };

          const tick = now => {
            if (disposed) return;
            const s = cfgRef.current;
            const dtMs = last ? Math.min(50, Math.max(1, now - last)) : 16.6;
            last = now;
            if (!s.still && !systemReduced) {
              elapsedMs += dtMs;
              revealElapsedRef.current = Math.min(INTRO_SECONDS, revealElapsedRef.current + dtMs / 1000);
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

    // Canvas 2D fallback (identical 3-lobe top-canopy geometry + OLED/studio melt)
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
      const dtMs = last ? Math.min(50, Math.max(1, now - last)) : 16.6;
      last = now;
      if (!s.still && !systemReduced) {
        elapsedMs += dtMs;
        revealElapsedRef.current = Math.min(INTRO_SECONDS, revealElapsedRef.current + dtMs / 1000);
      }
      drawCanopy2D(ctx2d, canvas.width, canvas.height, s.night, s.quiet, elapsedMs, computeReveal());
      if (!s.still && !systemReduced && !document.hidden) {
        raf = requestAnimationFrame(tick2d);
      }
    };

    resize2d();
    drawCanopy2D(
      ctx2d,
      canvas.width,
      canvas.height,
      cfgRef.current.night,
      cfgRef.current.quiet,
      elapsedMs,
      computeReveal(),
    );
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
