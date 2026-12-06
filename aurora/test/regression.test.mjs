import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { createRequire } from 'node:module';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';
import { JSDOM } from 'jsdom';

const require = createRequire(import.meta.url);
globalThis.IS_REACT_ACT_ENVIRONMENT = true;
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const auroraDir = path.resolve(__dirname, '..');
const repoRoot = path.resolve(auroraDir, '..');
const assetsUiDir = path.join(repoRoot, 'app', 'src', 'main', 'assets', 'ui');
const orbsDir = path.join(repoRoot, 'app', 'src', 'main', 'assets', 'orbs');

const baseDom = new JSDOM('<!doctype html><html><body><div id="root"></div></body></html>', {
  url: 'https://appassets.androidplatform.net/assets/ui/index.html',
  pretendToBeVisual: true,
});

function bindDomGlobals(dom) {
  globalThis.window = dom.window;
  globalThis.document = dom.window.document;
  Object.defineProperty(globalThis, 'navigator', {
    value: dom.window.navigator,
    configurable: true,
  });
  globalThis.HTMLElement = dom.window.HTMLElement;
  globalThis.HTMLInputElement = dom.window.HTMLInputElement;
  globalThis.HTMLTextAreaElement = dom.window.HTMLTextAreaElement;
  globalThis.HTMLSelectElement = dom.window.HTMLSelectElement;
  globalThis.Element = dom.window.Element;
  globalThis.Node = dom.window.Node;
  globalThis.Event = dom.window.Event;
  globalThis.CustomEvent = dom.window.CustomEvent;
  globalThis.getComputedStyle = dom.window.getComputedStyle;
  globalThis.requestAnimationFrame = cb => setTimeout(() => cb(Date.now()), 0);
  globalThis.cancelAnimationFrame = id => clearTimeout(id);
  dom.window.requestAnimationFrame = globalThis.requestAnimationFrame;
  dom.window.cancelAnimationFrame = globalThis.cancelAnimationFrame;
  dom.window.HTMLCanvasElement.prototype.getContext = () => null;
  dom.window.matchMedia = () => ({
    matches: false,
    addEventListener: () => {},
    removeEventListener: () => {},
  });
}
bindDomGlobals(baseDom);

const compiled = await build({
  stdin: {
    contents: `
      import React, { act } from 'react';
      import { createRoot } from 'react-dom/client';
      import App from './src/App.jsx';
      import {
        ALL_ORB_STYLES,
        createInitialVoiceState,
        createInitialWebState,
        createMockNativeBridge,
        resetFallbackMock,
        setupTaskAiReceiver,
      } from './src/bridge/nativeBridge.js';
      import { parseOrbBinary } from './src/components/ThinkingOrb.jsx';
      import { computeNextDailyWallClockMillis } from './src/utils/formatters.js';
      export {
        React,
        act,
        createRoot,
        App,
        ALL_ORB_STYLES,
        createInitialVoiceState,
        createInitialWebState,
        createMockNativeBridge,
        resetFallbackMock,
        setupTaskAiReceiver,
        parseOrbBinary,
        computeNextDailyWallClockMillis,
      };
    `,
    resolveDir: auroraDir,
    loader: 'jsx',
  },
  bundle: true,
  write: false,
  format: 'cjs',
  platform: 'neutral',
  mainFields: ['module', 'main'],
  external: ['react', 'react-dom', 'react-dom/client'],
  jsx: 'automatic',
});

const cjsModule = { exports: {} };
new Function('exports', 'require', 'module', compiled.outputFiles[0].text)(cjsModule.exports, require, cjsModule);
const uiMod = cjsModule.exports;

function setupDom(initialState = {}, initialVoice = {}) {
  const dom = baseDom;
  dom.window.document.documentElement.removeAttribute('data-theme');
  dom.window.document.documentElement.removeAttribute('data-reduced-motion');
  dom.window.document.documentElement.style.cssText = '';
  dom.window.document.body.innerHTML = '<div id="root"></div>';

  uiMod.resetFallbackMock();
  const mock = uiMod.createMockNativeBridge(initialState, initialVoice);
  dom.window.TaskAiNative = mock;
  uiMod.setupTaskAiReceiver();

  const rootEl = dom.window.document.getElementById('root');
  const root = uiMod.createRoot(rootEl);

  return {
    dom,
    mock,
    rootEl,
    render: async () => {
      await uiMod.act(async () => {
        root.render(uiMod.React.createElement(uiMod.App));
      });
    },
    receive: async (type, payload) => {
      await uiMod.act(async () => {
        dom.window.__TASKAI__.receive(type, typeof payload === 'string' ? payload : JSON.stringify(payload));
      });
    },
    cleanup: async () => {
      await uiMod.act(async () => {
        root.unmount();
      });
    },
  };
}

async function clickEl(el) {
  assert.ok(el, 'Expected element to click');
  await uiMod.act(async () => {
    el.dispatchEvent(new globalThis.window.MouseEvent('click', { bubbles: true, cancelable: true }));
  });
}

async function setInputValue(el, value) {
  assert.ok(el, 'Expected input element');
  await uiMod.act(async () => {
    const proto =
      el.tagName === 'TEXTAREA'
        ? globalThis.window.HTMLTextAreaElement.prototype
        : el.tagName === 'SELECT'
          ? globalThis.window.HTMLSelectElement.prototype
          : globalThis.window.HTMLInputElement.prototype;
    const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
    if (setter) setter.call(el, value);
    else el.value = value;
    el.dispatchEvent(new globalThis.window.Event(el.tagName === 'SELECT' ? 'change' : 'input', { bubbles: true }));
  });
}

function findButtonByText(container, text) {
  return [...container.querySelectorAll('button')].find(b => b.textContent.replace(/\s+/g, ' ').trim().includes(text));
}

async function walkFiles(dir) {
  const out = [];
  const entries = await readdir(dir, { withFileTypes: true });
  for (const e of entries) {
    const full = path.join(dir, e.name);
    if (e.isDirectory()) out.push(...(await walkFiles(full)));
    else out.push(full);
  }
  return out;
}

test('production IIFE bundle mounts in jsdom without errors and all 18 .orb binaries decode cleanly', async () => {
  const orbFiles = (await readdir(orbsDir)).filter(f => f.endsWith('.orb')).sort();
  assert.equal(orbFiles.length, 18, 'All 9 OrbStyles x 2 sizes (20, 64) must exist');
  for (const file of orbFiles) {
    const parsed = uiMod.parseOrbBinary(await readFile(path.join(orbsDir, file)));
    assert.equal(parsed.frameCount, 132, `${file} must have 132 frames`);
  }

  const indexHtml = await readFile(path.join(assetsUiDir, 'index.html'), 'utf8');
  const appJs = await readFile(path.join(assetsUiDir, 'app.js'), 'utf8');
  const prodDom = new JSDOM(indexHtml, {
    url: 'https://appassets.androidplatform.net/assets/ui/index.html',
    runScripts: 'outside-only',
    pretendToBeVisual: true,
  });
  const errors = [];
  const calls = [];
  prodDom.window.addEventListener('error', e => errors.push(String(e.error || e.message)));
  prodDom.window.HTMLCanvasElement.prototype.getContext = () => null;
  prodDom.window.matchMedia = () => ({ matches: false, addEventListener: () => {}, removeEventListener: () => {} });
  prodDom.window.TaskAiNative = new Proxy(
    {},
    {
      get(_, prop) {
        return (...args) => {
          calls.push(String(prop));
          if (prop === 'onUiReady') {
            prodDom.window.__TASKAI__.receive(
              'state',
              JSON.stringify(uiMod.createInitialWebState({ userName: 'ProdTester' })),
            );
          }
        };
      },
    },
  );
  try {
    prodDom.window.eval(appJs);
    const deadline = Date.now() + 2000;
    while (
      Date.now() < deadline &&
      (!calls.includes('onUiReady') ||
        !prodDom.window.document.getElementById('root').textContent.includes('ProdTester'))
    ) {
      await new Promise(r => setTimeout(r, 25));
    }
    assert.deepEqual(errors, []);
    assert.ok(calls.includes('onUiReady'));
    assert.ok(prodDom.window.document.getElementById('root').textContent.includes('ProdTester'));
  } finally {
    prodDom.window.close();
  }
});

test('offline security, zero ui-ux-pro-max-skill, and zero Focus Mode / Cloud Gemini across aurora/src and assets/ui', async () => {
  const srcFiles = await walkFiles(path.join(auroraDir, 'src'));
  const uiFiles = await walkFiles(assetsUiDir);
  for (const f of [...srcFiles, ...uiFiles]) {
    if (!/\.(js|jsx|css|html)$/.test(f)) continue;
    const text = await readFile(f, 'utf8');
    assert.ok(!/ui-ux-pro-max/i.test(text), `Forbidden ui-ux-pro-max reference in ${f}`);
    assert.ok(!/focus\s*mode|focusguardian|cloud\s*gemini/i.test(text), `Forbidden legacy feature in ${f}`);
    assert.ok(!/\b(localStorage|sessionStorage|indexedDB)\b/.test(text), `Forbidden WebStorage usage in ${f}`);
    if (f.startsWith(path.join(auroraDir, 'src'))) {
      assert.ok(!/\b(eval\s*\(|new\s+Function\s*\(|dangerouslySetInnerHTML)\b/.test(text), `Unsafe eval/HTML in ${f}`);
    }
    const urls = text.match(/https?:\/\/[^\s"'`)<>]+/g) || [];
    for (const u of urls) {
      const allowed =
        u.startsWith('https://appassets.androidplatform.net') ||
        u.startsWith('https://devfolio.co/hackathons') ||
        u.startsWith('https://tailwindcss.com') ||
        u.startsWith('http://www.w3.org/') ||
        u.startsWith('https://react.dev/');
      assert.ok(allowed, `Unexpected external URL ${u} in ${f}`);
    }
  }
});

test('all 86 @JavascriptInterface methods and 8 receive events match TaskWebBridge.kt exactly', async () => {
  const bridgeKt = await readFile(path.join(repoRoot, 'app', 'src', 'main', 'java', 'dev', 'taskai', 'TaskWebBridge.kt'), 'utf8');
  const bridgeStart = bridgeKt.indexOf('class TaskAiBridge(');
  const bridgeEnd = bridgeKt.indexOf('\nclass TaskWebBridge(', bridgeStart);
  const bridgeBody = bridgeKt.slice(bridgeStart, bridgeEnd);

  const ktMethods = new Map();
  for (const m of bridgeBody.matchAll(/@JavascriptInterface\s+fun\s+(\w+)\s*\(([^)]*)\)/g)) {
    const params = m[2].trim() ? m[2].trim().split(',').map(p => p.trim()) : [];
    ktMethods.set(m[1], params);
  }
  assert.equal(ktMethods.size, 86);

  const nativeBridgeJs = await readFile(path.join(auroraDir, 'src', 'bridge', 'nativeBridge.js'), 'utf8');
  const nbBlock = nativeBridgeJs.slice(nativeBridgeJs.indexOf('export const nativeBridge = {'));
  const expectedNewWrappers = [
    'selectLocalLlmModel',
    'downloadLocalLlmModel',
    'cancelLocalLlmDownload',
    'removeLocalLlmModel',
    'selectNeuralTtsPack',
    'downloadNeuralTtsPack',
    'cancelNeuralTtsDownload',
    'removeNeuralTtsPack',
    'requestBatteryOptimizationPermission',
    'importLocalVoice',
    'selectEdgeTtsVoice',
    'fetchEdgeTtsVoices',
    'saveCustomTtsConfig',
    'testVoiceSource',
  ];
  for (const name of expectedNewWrappers) {
    assert.ok(new RegExp(`\\b${name}\\s*:`).test(nbBlock), `nativeBridge missing wrapper ${name}`);
    assert.ok(new RegExp(`ensureNative\\(\\)\\.${name}\\(`).test(nbBlock), `nativeBridge wrapper ${name} must invoke ensureNative().${name}`);
  }
  for (const [name, params] of ktMethods.entries()) {
    const re = new RegExp(`\\b${name}\\s*:`);
    assert.ok(re.test(nbBlock), `nativeBridge missing wrapper for @JavascriptInterface ${name}`);
    const callRe = new RegExp(`ensureNative\\(\\)\\.${name}\\(`);
    assert.ok(callRe.test(nbBlock), `nativeBridge wrapper for ${name} must call ensureNative().${name}(...)`);
    if (params.length === 0) {
      assert.ok(new RegExp(`ensureNative\\(\\)\\.${name}\\(\\)`).test(nbBlock), `${name} must pass 0 args`);
    }
  }

  const appJsx = await readFile(path.join(auroraDir, 'src', 'App.jsx'), 'utf8');
  for (const ev of ['state', 'voiceState', 'apps', 'ttsVoices', 'edgeVoices', 'insets', 'navigate', 'notice']) {
    assert.ok(appJsx.includes(`case '${ev}':`), `App.jsx missing __TASKAI__.receive case '${ev}'`);
  }
});

test('all 7 views + Voice Studio render cleanly in both Light (Glacier Pearl) and Dark (Polar Night) themes', async () => {
  const ctx = setupDom({
    userName: 'Priya',
    exactAlarmNeeded: true,
    entries: [
      { id: 1, kind: 'You', text: 'Hi Task AI', due: null, done: false },
      { id: 2, kind: 'Assistant', text: 'Hey Priya! Ready offline.', due: null, done: false },
      { id: 3, kind: 'Spoken reminder', text: 'Take medicine', due: Date.now() + 600_000, done: false, recurrenceRule: 'DAILY' },
      { id: 4, kind: 'Voice alarm', text: 'Wake up', due: Date.now() + 3_600_000, done: false },
      { id: 5, kind: 'Memory', text: 'Goal: GATE CS', due: null, done: false },
    ],
    settings: {
      ...uiMod.createInitialWebState().settings,
      canScheduleExact: false,
      overlayGranted: true,
    },
  });

  try {
    await ctx.render();
    for (const night of [false, true]) {
      await ctx.receive('state', { ...ctx.mock.getState(), night });
      const expectedTheme = night ? 'dark' : 'light';
      assert.equal(ctx.dom.window.document.documentElement.dataset.theme, expectedTheme);

      // Home (quiet = false)
      await clickEl(findButtonByText(ctx.rootEl, 'Home'));
      assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'home');
      assert.equal(ctx.rootEl.querySelector('[data-aurora-quiet]').dataset.auroraQuiet, 'false');
      assert.equal(ctx.rootEl.querySelector('[data-aurora-theme]').dataset.auroraTheme, expectedTheme);

      // Tasks via Brief chevron (quiet = true)
      await clickEl(ctx.rootEl.querySelector('button[aria-label="View full brief"]'));
      assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'tasks');
      assert.equal(ctx.rootEl.querySelector('[data-aurora-quiet]').dataset.auroraQuiet, 'true');
      assert.ok(ctx.rootEl.textContent.includes('Take medicine'));

      // Chat
      await clickEl(findButtonByText(ctx.rootEl, 'Chat'));
      assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'chat');
      assert.ok(ctx.rootEl.textContent.includes('Hey Priya! Ready offline.'));

      // Memory
      await clickEl(findButtonByText(ctx.rootEl, 'Memory'));
      assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'memory');
      assert.ok(ctx.rootEl.textContent.includes('Goal: GATE CS'));

      // Settings & Voice Studio
      await clickEl(findButtonByText(ctx.rootEl, 'Settings'));
      assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'settings');
      await clickEl(findButtonByText(ctx.rootEl, 'Voice Studio'));
      assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'voice-studio');
      assert.ok(ctx.rootEl.querySelector('[data-section="voice-studio"]'));

      // Reminders via Menu
      await clickEl(ctx.rootEl.querySelector('button[aria-label="Menu"]'));
      await clickEl(findButtonByText(ctx.rootEl.querySelector('[role="dialog"]'), 'Reminders'));
      assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'reminders');
      assert.ok(ctx.rootEl.textContent.includes('Wake up'));

      // Catalog via Menu
      await clickEl(ctx.rootEl.querySelector('button[aria-label="Menu"]'));
      await clickEl(findButtonByText(ctx.rootEl.querySelector('[role="dialog"]'), 'Capabilities'));
      const catDialog = ctx.rootEl.querySelector('[role="dialog"]');
      assert.ok(catDialog.textContent.includes('Supported Tasks & Capabilities'));
      await clickEl(catDialog.querySelector('button[aria-label="Close capabilities"]'));
    }
  } finally {
    await ctx.cleanup();
  }
});

test('Daily Habit HH:mm rollover boundary handles earlier, equal, later, month-end, and invalid times', () => {
  const now = new Date(2026, 11, 5, 14, 30, 15, 0).getTime(); // Dec 5, 2026 14:30:15
  const earlier = uiMod.computeNextDailyWallClockMillis('14:29', now);
  const equal = uiMod.computeNextDailyWallClockMillis('14:30', now);
  const later = uiMod.computeNextDailyWallClockMillis('14:31', now);

  assert.ok(earlier > now);
  assert.equal(new Date(earlier).getDate(), 6);
  assert.ok(equal > now);
  assert.equal(new Date(equal).getDate(), 6);
  assert.ok(later > now);
  assert.equal(new Date(later).getDate(), 5);

  const yearEnd = new Date(2026, 11, 31, 23, 50, 0, 0).getTime();
  const rolledYear = uiMod.computeNextDailyWallClockMillis('08:00', yearEnd);
  assert.equal(new Date(rolledYear).getFullYear(), 2027);
  assert.equal(new Date(rolledYear).getMonth(), 0);
  assert.equal(new Date(rolledYear).getDate(), 1);

  assert.equal(uiMod.computeNextDailyWallClockMillis('', now), null);
  assert.equal(uiMod.computeNextDailyWallClockMillis('24:00', now), null);
  assert.equal(uiMod.computeNextDailyWallClockMillis('12:60', now), null);
  assert.equal(uiMod.computeNextDailyWallClockMillis('invalid', now), null);
});

test('Composer enforces 5-photo cap, empty/whitespace draft guard, and voiceDraft reset behavior', async () => {
  const fivePhotos = [1, 2, 3, 4, 5].map(i => ({
    uri: `content://media/${i}`,
    thumbnailDataUrl: 'data:image/jpeg;base64,AA==',
  }));
  const ctx = setupDom({
    selectedPhotos: fivePhotos,
    settings: { ...uiMod.createInitialWebState().settings, islandSpeakReply: true },
  });

  try {
    await ctx.render();
    const attachBtn = ctx.rootEl.querySelector('button[aria-label="Attach up to five images"]');
    assert.equal(attachBtn.disabled, true, 'Attach button must disable at 5 photos');
    assert.ok(ctx.rootEl.textContent.includes('5/5 images · Offline OCR'));

    // Remove 1 photo -> re-enables attach button
    await clickEl(ctx.rootEl.querySelector('button[aria-label="Remove image"]'));
    assert.equal(ctx.rootEl.querySelector('button[aria-label="Attach up to five images"]').disabled, false);
    assert.ok(ctx.rootEl.textContent.includes('4/5 images · Offline OCR'));

    // Empty text WITH photos can still send
    const sendBtn = ctx.rootEl.querySelector('button[aria-label="Send message"]');
    assert.equal(sendBtn.disabled, false);
    await clickEl(sendBtn);
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'sendMessage' && c.args[0] === '' && c.args[1] === false));

    // Whitespace-only draft with 0 photos cannot send
    ctx.mock.clearCalls();
    const textarea = ctx.rootEl.querySelector('textarea[aria-label="Message Task AI"]');
    await setInputValue(textarea, '   \n  ');
    assert.equal(ctx.rootEl.querySelector('button[aria-label="Send message"]').disabled, true);
    await uiMod.act(async () => {
      textarea.dispatchEvent(new globalThis.window.KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    });
    assert.equal(ctx.mock.getCalls().some(c => c.method === 'sendMessage'), false);

    // voiceDraft true -> cleared to empty -> typed text must send speakReply=false
    await ctx.receive('navigate', { route: 'chat', draft: 'Voice phrase', appendDraft: true, voiceDraft: true });
    await setInputValue(ctx.rootEl.querySelector('textarea[aria-label="Message Task AI"]'), '');
    await setInputValue(ctx.rootEl.querySelector('textarea[aria-label="Message Task AI"]'), 'Typed phrase');
    await clickEl(ctx.rootEl.querySelector('button[aria-label="Send message"]'));
    const sendCall = ctx.mock.getCalls().find(c => c.method === 'sendMessage');
    assert.deepEqual(sendCall.args, ['Typed phrase', false]);
  } finally {
    await ctx.cleanup();
  }
});

test('3-option spoken reminder modal controls and App Picker filtering work end-to-end', async () => {
  const ctx = setupDom({
    activeProactiveAlert: {
      id: 91,
      title: 'Drink water',
      due: Date.now() + 60_000,
      isRecurring: false,
      triggeredAt: Date.now(),
    },
  });

  try {
    await ctx.render();
    let dialog = ctx.rootEl.querySelector('[role="dialog"]');
    assert.ok(dialog.textContent.includes('Done · Thank you'));
    assert.ok(dialog.textContent.includes('Snooze 5 min'));
    assert.ok(dialog.textContent.includes('Pick time'));

    // Click Pick time -> dismissProactiveAlert + opens PickDateTimeModal -> Save time -> rescheduleSpoken
    await clickEl(findButtonByText(dialog, 'Pick time'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'dismissProactiveAlert' && c.args[0] === 91));
    dialog = ctx.rootEl.querySelector('[role="dialog"]');
    assert.ok(dialog.textContent.includes('When should I remind you again?'));
    await clickEl(findButtonByText(dialog, 'Save time'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'rescheduleSpoken' && c.args[0] === 91));

    // App Picker search filtering & empty state
    await ctx.receive('navigate', { openDialog: 'app-picker', query: 'Spotify' });
    dialog = ctx.rootEl.querySelector('[role="dialog"]');
    const searchInput = dialog.querySelector('input[aria-label="Search installed apps"]');
    await setInputValue(searchInput, 'zzznonexistent');
    assert.ok(dialog.textContent.includes('No matching launcher apps.'));
    await setInputValue(searchInput, 'Clock');
    await clickEl(findButtonByText(dialog, 'Clock'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'launchApp' && c.args[0] === 'com.google.android.deskclock'));
  } finally {
    await ctx.cleanup();
  }
});

test('Dark theme (Polar Night) primary buttons and active pills must not rely on OS prefers-color-scheme or white-on-cyan', async () => {
  const builtCss = await readFile(path.join(assetsUiDir, 'app.css'), 'utf8');
  const primitives = await readFile(path.join(auroraDir, 'src', 'components', 'GlassPrimitives.jsx'), 'utf8');

  // Verify dark theme foreground contrast on --accent (#7be4ec in Polar Night) is tied to [data-theme="dark"] / --accent-ink,
  // NOT gated solely on OS @media (prefers-color-scheme:dark)
  assert.ok(
    !builtCss.includes('@media (prefers-color-scheme:dark){.dark\\:text-\\[\\#071019\\]'),
    'Primary button dark ink must follow [data-theme="dark"] (--accent-ink / @custom-variant dark), not OS prefers-color-scheme',
  );
  assert.ok(
    !/bg-\[var\(--accent\)\]\s+text-white\b/.test(primitives) || primitives.includes('--accent-ink'),
    'GlassButton primary & GlassPill active must use adaptive --accent-ink so dark-theme #7be4ec buttons do not render white text',
  );
});

test('Proactive Permission Check Card consolidates 3 permissions on Home, Reminders & Settings without duplicate banner', async () => {
  // 1. All granted -> hidden on Home, visible with Granted status on Reminders & Settings
  const allOkCtx = setupDom({
    settings: {
      ...uiMod.createInitialWebState().settings,
      notificationsEnabled: true,
      canScheduleExact: true,
      batteryOptimizationUnrestricted: true,
    },
  });
  try {
    await allOkCtx.render();
    assert.equal(allOkCtx.rootEl.querySelector('[data-permission-card="true"]'), null, 'Home hides permission card when all granted');

    await allOkCtx.receive('navigate', { route: 'reminders' });
    const remCard = allOkCtx.rootEl.querySelector('[data-permission-card="true"]');
    assert.ok(remCard, 'RemindersScreen always renders permission card');
    assert.ok(remCard.textContent.includes('Notifications'));
    assert.ok(remCard.textContent.includes('Exact Alarms'));
    assert.ok(remCard.textContent.includes('Battery Optimization Unrestricted'));
    assert.ok(remCard.textContent.includes('Granted'));
  } finally {
    await allOkCtx.cleanup();
  }

  // 2. Missing permissions -> single compact card on Home (no duplicate exact-alarm banner) and session-dismissible
  const missingCtx = setupDom({
    exactAlarmNeeded: true,
    settings: {
      ...uiMod.createInitialWebState().settings,
      notificationsEnabled: false,
      canScheduleExact: false,
      batteryOptimizationUnrestricted: false,
    },
  });
  try {
    await missingCtx.render();
    const cards = missingCtx.rootEl.querySelectorAll('[data-permission-card="true"]');
    assert.equal(cards.length, 1, 'Home shows single consolidated permission card');
    assert.equal(missingCtx.rootEl.querySelector('button[aria-label="Dismiss exact alarm banner"]'), null, 'Old duplicate exact-alarm banner must not render');
    assert.ok(cards[0].textContent.includes('Notifications'));
    assert.ok(cards[0].textContent.includes('Exact Alarms'));
    assert.ok(cards[0].textContent.includes('Battery Optimization Unrestricted'));

    await clickEl(findButtonByText(cards[0], 'Fix'));
    assert.ok(missingCtx.mock.getCalls().some(c => c.method === 'requestBatteryOptimizationPermission'));

    // Dismiss card for session
    const dismissBtn = missingCtx.rootEl.querySelector('button[aria-label="Dismiss permission check"]');
    if (dismissBtn) {
      await clickEl(dismissBtn);
      assert.equal(missingCtx.rootEl.querySelector('[data-permission-card="true"]'), null);
    }
  } finally {
    await missingCtx.cleanup();
  }
});

test('ProactiveAlertModal is suppressed when rescheduleTargetId is active so Pick time opens PickDateTimeModal cleanly', async () => {
  const ctx = setupDom({
    activeProactiveAlert: {
      id: 88,
      title: 'Evening study',
      due: Date.now() + 60_000,
      isRecurring: false,
      triggeredAt: Date.now(),
    },
    rescheduleTargetId: 88,
  });
  try {
    await ctx.render();
    const dialog = ctx.rootEl.querySelector('[role="dialog"]');
    assert.ok(dialog, 'PickDateTimeModal must be open');
    assert.ok(dialog.textContent.includes('When should I remind you again?'));
    assert.ok(!dialog.textContent.includes('Done · Thank you'), 'ProactiveAlertModal must be suppressed while rescheduling');
  } finally {
    await ctx.cleanup();
  }
});
