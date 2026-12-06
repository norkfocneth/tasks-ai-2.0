import React, { useEffect, useRef, useState } from 'react';

const FRAME_COUNT = 132;
const PERIOD = 120;
const BLEND = FRAME_COUNT - PERIOD;
const clipCache = new Map();

/**
 * Parses TaskAI's exact binary `.orb` animation file format (little-endian):
 * Each of 132 frames begins with uint16 lineCount + uint16 dotCount, followed by:
 *   - lineCount * 11 bytes: int16 x1, int16 y1, int16 x2, int16 y2, int16 strokeWidth, uint8 alpha
 *   - dotCount  * 7  bytes: int16 x, int16 y, int16 radius, uint8 alpha
 * All int16 coordinates/widths/radii are fixed-point scaled by 1/128.
 */
export function parseOrbBinary(arrayBuffer) {
  const bytes = arrayBuffer instanceof Uint8Array ? arrayBuffer : new Uint8Array(arrayBuffer);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const offsets = new Int32Array(FRAME_COUNT);
  let cursor = 0;
  for (let frame = 0; frame < FRAME_COUNT; frame++) {
    if (cursor + 4 > bytes.byteLength) {
      throw new Error(`Orb binary truncated at frame ${frame}`);
    }
    offsets[frame] = cursor;
    const lines = view.getUint16(cursor, true);
    const dots = view.getUint16(cursor + 2, true);
    cursor += 4 + 11 * lines + 7 * dots;
  }
  if (cursor !== bytes.byteLength) {
    throw new Error(`Orb binary size mismatch: expected ${cursor}, got ${bytes.byteLength}`);
  }
  return { view, offsets, frameCount: FRAME_COUNT };
}

function paintOrbFrame(ctx, parsed, frame, fade, gradient) {
  const { view, offsets } = parsed;
  let i = offsets[frame];
  const lines = view.getUint16(i, true);
  const dots = view.getUint16(i + 2, true);
  i += 4;

  ctx.strokeStyle = gradient;
  ctx.fillStyle = gradient;
  ctx.lineCap = 'round';

  for (let l = 0; l < lines; l++) {
    const x1 = view.getInt16(i, true) / 128;
    const y1 = view.getInt16(i + 2, true) / 128;
    const x2 = view.getInt16(i + 4, true) / 128;
    const y2 = view.getInt16(i + 6, true) / 128;
    const strokeW = view.getInt16(i + 8, true) / 128;
    const alpha = (view.getUint8(i + 10) / 255) * fade;
    ctx.globalAlpha = Math.max(0, Math.min(1, alpha));
    ctx.lineWidth = Math.max(0.25, strokeW);
    ctx.beginPath();
    ctx.moveTo(x1, y1);
    ctx.lineTo(x2, y2);
    ctx.stroke();
    i += 11;
  }

  for (let d = 0; d < dots; d++) {
    const x = view.getInt16(i, true) / 128;
    const y = view.getInt16(i + 2, true) / 128;
    const r = Math.max(0.2, view.getInt16(i + 4, true) / 128);
    const alpha = (view.getUint8(i + 6) / 255) * fade;
    ctx.globalAlpha = Math.max(0, Math.min(1, alpha));
    ctx.beginPath();
    ctx.arc(x, y, r, 0, Math.PI * 2);
    ctx.fill();
    i += 7;
  }
  ctx.globalAlpha = 1;
}

async function loadOrbClip(key) {
  if (clipCache.has(key)) return clipCache.get(key);
  if (typeof fetch !== 'function') return null;
  const promise = (async () => {
    try {
      const res = await fetch(`/assets/orbs/${key}.orb`);
      if (!res.ok) return null;
      const buf = await res.arrayBuffer();
      return parseOrbBinary(buf);
    } catch {
      return null;
    }
  })();
  clipCache.set(key, promise);
  return promise;
}

export default function ThinkingOrb({
  size = 32,
  style = 'Listening',
  animated = true,
  night = false,
  reducedMotion = false,
  className = '',
}) {
  const grid = size >= 48 ? 64 : 20;
  const key = `${String(style || 'Listening').toLowerCase()}_${grid}`;
  const canvasRef = useRef(null);
  const [clip, setClip] = useState(null);

  useEffect(() => {
    let active = true;
    loadOrbClip(key).then(parsed => {
      if (active) setClip(parsed);
    });
    return () => {
      active = false;
    };
  }, [key]);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas || !clip) return undefined;
    let ctx = null;
    try {
      ctx = canvas.getContext('2d');
    } catch {
      ctx = null;
    }
    if (!ctx) return undefined;

    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    canvas.width = Math.round(size * dpr);
    canvas.height = Math.round(size * dpr);

    const grad = ctx.createLinearGradient(0, 0, grid, grid * 0.75);
    grad.addColorStop(0, night ? '#83e8ef' : '#006d79');
    grad.addColorStop(1, night ? '#ffb5d3' : '#a12b68');

    const drawIndex = idx => {
      ctx.save();
      ctx.clearRect(0, 0, canvas.width, canvas.height);
      ctx.scale((size * dpr) / grid, (size * dpr) / grid);
      if (idx < BLEND) {
        const fade = idx / BLEND;
        paintOrbFrame(ctx, clip, PERIOD + idx, 1 - fade, grad);
        paintOrbFrame(ctx, clip, idx, fade, grad);
      } else {
        paintOrbFrame(ctx, clip, idx, 1, grad);
      }
      ctx.restore();
    };

    const sysReduce = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
    if (!animated || reducedMotion || sysReduce) {
      drawIndex(18);
      return undefined;
    }

    let raf = 0;
    const start = performance.now();
    const durationMs = (PERIOD * 1000) / 30;
    const loop = now => {
      const elapsed = (now - start) % durationMs;
      const idx = Math.min(PERIOD - 1, Math.floor((elapsed / durationMs) * PERIOD));
      drawIndex(idx);
      raf = requestAnimationFrame(loop);
    };
    raf = requestAnimationFrame(loop);
    return () => cancelAnimationFrame(raf);
  }, [clip, size, grid, animated, night, reducedMotion]);

  if (!clip) {
    // Deterministic crisp SVG prism orb fallback for headless DOM tests & initial frame
    const c1 = night ? '#83e8ef' : '#07707c';
    const c2 = night ? '#f2aacb' : '#a63467';
    return (
      <svg
        width={size}
        height={size}
        viewBox="0 0 64 64"
        className={`shrink-0 ${className}`}
        data-orb-style={style}
        data-orb-fallback="true"
        aria-hidden="true"
      >
        <defs>
          <linearGradient id={`orb-${key}`} x1="0%" y1="0%" x2="100%" y2="85%">
            <stop offset="0%" stopColor={c1} />
            <stop offset="100%" stopColor={c2} />
          </linearGradient>
        </defs>
        <circle cx="32" cy="32" r="24" stroke={`url(#orb-${key})`} strokeWidth="2.2" fill="none" opacity="0.55" />
        <ellipse
          cx="32"
          cy="32"
          rx="23"
          ry="11"
          transform="rotate(-24 32 32)"
          stroke={`url(#orb-${key})`}
          strokeWidth="2"
          fill="none"
          opacity="0.82"
        />
        <ellipse
          cx="32"
          cy="32"
          rx="23"
          ry="11"
          transform="rotate(28 32 32)"
          stroke={`url(#orb-${key})`}
          strokeWidth="1.8"
          fill="none"
          opacity="0.72"
        />
        <circle cx="32" cy="32" r="4.2" fill={`url(#orb-${key})`} />
        <circle cx="17" cy="24" r="2.2" fill={c1} opacity="0.85" />
        <circle cx="47" cy="40" r="2.2" fill={c2} opacity="0.85" />
      </svg>
    );
  }

  return (
    <canvas
      ref={canvasRef}
      width={size}
      height={size}
      style={{ width: size, height: size }}
      className={`shrink-0 ${className}`}
      data-orb-style={style}
      aria-hidden="true"
    />
  );
}
