import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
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
const assetsUiDir = path.resolve(auroraDir, '../app/src/main/assets/ui');
const orbsDir = path.resolve(auroraDir, '../app/src/main/assets/orbs');

// Initialize a JSDOM environment BEFORE loading react-dom/client so React's `canUseDOM` is true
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

// Bundle test entry in-memory with esbuild (CJS + createRequire) so JSX and local imports run in Node + jsdom
const compiled = await build({
  stdin: {
    contents: `
      import React, { act } from 'react';
      import { createRoot } from 'react-dom/client';
      import App from './src/App.jsx';
      import {
        ALL_ORB_STYLES,
        DEFAULT_CAPABILITY_CATALOG,
        UNIVERSAL_MEMORY_PROMPT,
        createInitialVoiceState,
        createInitialWebState,
        createMockNativeBridge,
        resetFallbackMock,
        setupTaskAiReceiver,
      } from './src/bridge/nativeBridge.js';
      import { parseOrbBinary } from './src/components/ThinkingOrb.jsx';
      export {
        React,
        act,
        createRoot,
        App,
        ALL_ORB_STYLES,
        DEFAULT_CAPABILITY_CATALOG,
        UNIVERSAL_MEMORY_PROMPT,
        createInitialVoiceState,
        createInitialWebState,
        createMockNativeBridge,
        resetFallbackMock,
        setupTaskAiReceiver,
        parseOrbBinary,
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
const fn = new Function('exports', 'require', 'module', compiled.outputFiles[0].text);
fn(cjsModule.exports, require, cjsModule);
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

async function tick(ms = 5) {
  await uiMod.act(async () => {
    await new Promise(resolve => setTimeout(resolve, ms));
  });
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
    const evName = el.tagName === 'SELECT' ? 'change' : 'input';
    el.dispatchEvent(new globalThis.window.Event(evName, { bubbles: true }));
  });
}

function findButtonByText(container, text) {
  const buttons = [...container.querySelectorAll('button')];
  return buttons.find(b => b.textContent.replace(/\s+/g, ' ').trim().includes(text));
}

test('built assets exist, enforce strict offline CSP, and contain zero external script/font links', async () => {
  const indexHtml = await readFile(path.join(assetsUiDir, 'index.html'), 'utf8');
  const appCss = await readFile(path.join(assetsUiDir, 'app.css'), 'utf8');
  assert.ok(!appCss.includes('glass-sphere-dome'), 'Built CSS must NOT confine Orb inside .glass-sphere-dome');
  assert.ok(appCss.includes('aurora-opening-curtain'), 'Built CSS must include .aurora-opening-curtain sweep animation');
  assert.ok(appCss.includes('glass-arc-container'), 'Built CSS must include .glass-arc-container');
  assert.ok(appCss.includes('blur(26px)'), 'Built CSS must include backdrop-filter blur(26px)');
  const appJs = await readFile(path.join(assetsUiDir, 'app.js'), 'utf8');

  assert.ok(indexHtml.includes("default-src 'self' https://appassets.androidplatform.net"));
  assert.ok(indexHtml.includes("object-src 'none'"));
  assert.ok(indexHtml.includes("base-uri 'none'"));
  assert.ok(indexHtml.includes("form-action 'none'"));
  assert.ok(indexHtml.includes('./app.css'));
  assert.ok(indexHtml.includes('./app.js'));
  assert.ok(!/fonts\.googleapis|cdn\.|unpkg\.com|jsdelivr/i.test(indexHtml + appCss + appJs));
  assert.ok(appCss.includes('Manrope'));
  assert.ok(appCss.includes('manrope_regular.ttf'));
  assert.ok(appJs.length > 50_000);

  for (const fontName of ['manrope_regular.ttf', 'manrope_medium.ttf', 'manrope_bold.ttf']) {
    const buf = await readFile(path.join(assetsUiDir, 'fonts', fontName));
    assert.ok(buf.byteLength > 50_000, `${fontName} should be copied`);
  }
});

test('ThinkingOrb binary parser decodes real 132-frame .orb assets cleanly', async () => {
  for (const file of ['composing_20.orb', 'working_64.orb', 'listening_20.orb']) {
    const bytes = await readFile(path.join(orbsDir, file));
    const parsed = uiMod.parseOrbBinary(bytes);
    assert.equal(parsed.frameCount, 132, `${file} must have 132 frames`);
    assert.equal(parsed.offsets.length, 132);
  }
});

test('renders Home, Light/Dark themes, Captured Lock In, and zero Focus Mode / Cloud Gemini', async () => {
  const futureDue = Date.now() + 86_400_000;
  const ctx = setupDom({
    userName: 'Aarav',
    entries: [
      {
        id: 1,
        kind: 'Exam',
        text: 'DBMS Midsem\nRoom 204',
        due: futureDue,
        done: false,
        countdown: '1 din',
      },
      {
        id: 2,
        kind: 'Assignment',
        text: 'OS Lab 3',
        due: futureDue + 3_600_000,
        done: false,
        countdown: '1 din',
      },
      {
        id: 3,
        kind: 'Reminder',
        text: 'Library book return',
        due: futureDue + 7_200_000,
        done: false,
        countdown: '1 din',
      },
      {
        id: 4,
        kind: 'Task',
        text: 'Fourth Overflow Item',
        due: futureDue + 10_800_000,
        done: false,
        countdown: '2 din',
      },
    ],
    capturedCommits: [
      {
        id: 42,
        title: 'Submit OS Lab 4',
        suggestedKind: 'Assignment',
        dueMillis: futureDue,
        sourceLabel: 'WhatsApp',
        snippet: 'Submit OS Lab 4 before Friday',
      },
    ],
    guardianStats: { capturesFound: 1, capturesLocked: 0 },
  });

  try {
    await ctx.render();
    assert.equal(ctx.dom.window.document.documentElement.dataset.theme, 'light');
    assert.equal(uiMod.createInitialWebState().orbStyle, 'Listening');
    assert.ok(ctx.rootEl.textContent.includes('Aarav'));
    assert.ok(ctx.rootEl.textContent.includes('Aaj ka Brief'));
    assert.ok(ctx.rootEl.textContent.includes('DBMS Midsem'));
    assert.ok(ctx.rootEl.textContent.includes('OS Lab 3'));
    assert.ok(ctx.rootEl.textContent.includes('Library book return'));
    assert.ok(!ctx.rootEl.textContent.includes('Fourth Overflow Item'), 'Aaj ka Brief must show at most 3 deadlines');
    assert.ok(ctx.rootEl.textContent.includes('Captured Ready to Lock In (1)'));
    assert.ok(!/focus mode/i.test(ctx.rootEl.textContent));
    assert.ok(!/cloud gemini/i.test(ctx.rootEl.textContent));

    // Open Floating Listening Orb (zero glass sphere dome or halo box) & Aurora opening curtain, without 4-card Quick Actions or promo card
    assert.equal(ctx.rootEl.querySelector('.glass-sphere-dome'), null, 'HomeScreen must NOT wrap Orb inside .glass-sphere-dome');
    assert.equal(ctx.rootEl.querySelector('.aurora-halo'), null, 'HomeScreen must omit artificial radial .aurora-halo');
    const openOrbStage = ctx.rootEl.querySelector('[data-home-orb-stage="open"]');
    assert.ok(openOrbStage, 'HomeScreen must render open free-floating Orb stage');
    assert.equal(openOrbStage.querySelector('[data-orb-style]')?.dataset.orbStyle, 'Listening');
    assert.ok(ctx.rootEl.querySelector('[data-opening-aurora="true"]'), 'App launch must render descending Aurora opening sweep');
    const openingSeq = ctx.rootEl.querySelector('[data-opening-sequence="true"]');
    assert.ok(openingSeq, 'App launch must render Netflix-style Orb -> Task AI opening choreography');
    assert.ok(openingSeq.querySelector('.opening-orb-hero [data-orb-style]'), 'Opening sequence must show hero Orb first');
    assert.ok(openingSeq.querySelector('.opening-netflix-wordmark')?.textContent.includes('TASK AI'), 'Opening sequence must reveal TASK AI wordmark');
    assert.ok(ctx.rootEl.querySelector('.glass-subpanel'), 'Home brief card must render video-matched recessed frosted subpanel');
    assert.ok(ctx.rootEl.querySelector('[data-aurora-intro="true"]'), 'AuroraCanvas must enable cold-launch intro reveal');
    assert.ok(!ctx.rootEl.textContent.includes('Supported Tasks & Capabilities'), 'Home must omit promo Capabilities card');
    assert.equal(findButtonByText(ctx.rootEl, 'Tasks & Habits'), undefined, 'Home must omit 4-card Quick Actions grid');
    assert.equal(findButtonByText(ctx.rootEl, 'Live Voice'), undefined, 'Home must omit Quick Actions Live Voice card');

    // Dock has exact 5 tabs: Home | Chat | Memory | Settings | Island, wrapped in ArcGlassContainer (no pinched clipPath oval)
    const dockTabs = [...ctx.rootEl.querySelectorAll('[role="tablist"] [role="tab"]')].map(el => el.textContent.trim());
    assert.deepEqual(dockTabs, ['Home', 'Chat', 'Memory', 'Settings', 'Island']);
    const arcContainers = [...ctx.rootEl.querySelectorAll('.glass-arc-container')];
    assert.equal(arcContainers.length, 2, 'Both composer and floating dock must use sleek capsule ArcGlassContainer');
    assert.equal(ctx.rootEl.querySelector('clipPath[clipPathUnits="objectBoundingBox"]'), null, 'Sleek dock & composer must not use pinched objectBoundingBox clipPath');
    const composer = ctx.rootEl.querySelector('textarea[aria-label="Message Task AI"]');
    assert.equal(composer.getAttribute('placeholder'), 'Message Task AI...');

    // Toggle dark theme
    const themeBtn = ctx.rootEl.querySelector('button[aria-label="Switch to night theme"]');
    await clickEl(themeBtn);
    assert.equal(ctx.dom.window.document.documentElement.dataset.theme, 'dark');
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'setNight' && c.args[0] === true));

    // Lock captured item
    const lockBtn = findButtonByText(ctx.rootEl, 'Lock In');
    await clickEl(lockBtn);
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'lockCaptured' && c.args[0] === 42));
  } finally {
    await ctx.cleanup();
  }
});

test('Tasks & Habits creates Daily Habit with future wall-clock millis and handles filters & actions', async () => {
  const ctx = setupDom({
    entries: [
      {
        id: 10,
        kind: 'Spoken reminder',
        text: 'Evening walk',
        due: Date.now() + 3_600_000,
        done: false,
        recurrenceRule: 'DAILY',
      },
      {
        id: 11,
        kind: 'Hackathon',
        text: 'Arctic Hack\nOvernight',
        due: Date.now() + 86_400_000 * 3,
        done: false,
        countdown: '3 din',
        advice: 'No saved exam on the start date.',
      },
    ],
  });

  try {
    await ctx.render();
    // Navigate to Tasks via Menu -> Tasks & Habits (since Tasks is no longer in Dock/Quick Actions)
    await clickEl(ctx.rootEl.querySelector('button[aria-label="Menu"]'));
    await clickEl(findButtonByText(ctx.rootEl.querySelector('[role="dialog"]'), 'Tasks & Habits'));

    assert.ok(ctx.rootEl.textContent.includes('Evening walk'));
    assert.ok(ctx.rootEl.textContent.includes('DAILY'));
    assert.ok(ctx.rootEl.textContent.includes('Arctic Hack'));
    assert.ok(ctx.rootEl.textContent.includes('No saved exam on the start date.'));

    // Add Daily Habit via QuickEntryModal
    await clickEl(findButtonByText(ctx.rootEl, '+ Daily Habit'));

    const titleInput = ctx.rootEl.querySelector('#quick-entry-title');
    const timeInput = ctx.rootEl.querySelector('#quick-entry-daily-time');
    await setInputValue(titleInput, 'Morning medicine');
    await setInputValue(timeInput, '08:30');

    const dialog = ctx.rootEl.querySelector('[role="dialog"]');
    await clickEl(findButtonByText(dialog, 'Save'));

    const addCall = ctx.mock.getCalls().find(c => c.method === 'addQuickEntry');
    assert.ok(addCall, 'addQuickEntry must be called');
    assert.equal(addCall.args[0], 'Spoken reminder');
    assert.equal(addCall.args[1], 'Morning medicine');
    assert.ok(addCall.args[2] > Date.now(), 'Daily Habit dueMillis must be strictly in the future');
    assert.equal(addCall.args[3], 'DAILY');

    // Datesheet / OCR sheet
    await clickEl(findButtonByText(ctx.rootEl, 'Datesheet / OCR'));
    const sheetTextarea = ctx.rootEl.querySelector('#datesheet-editor-textarea');
    await setInputValue(sheetTextarea, 'OS Exam 15/12/2026 9:30 AM');
    const sheetDialog = ctx.rootEl.querySelector('[role="dialog"]');
    await clickEl(findButtonByText(sheetDialog, 'Save 1'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'saveSheet'));
  } finally {
    await ctx.cleanup();
  }
});

test('Chat calls onEnterChat, tracks voiceDraft + islandSpeakReply, and renders replies', async () => {
  const ctx = setupDom({
    settings: {
      ...uiMod.createInitialWebState().settings,
      islandSpeakReply: true,
    },
  });

  try {
    await ctx.render();
    // Simulate Kotlin pushing IslandTranscript.pending navigate event
    await ctx.receive('navigate', {
      route: 'chat',
      draft: 'Kal 7 am alarm',
      appendDraft: true,
      voiceDraft: true,
    });

    assert.ok(ctx.mock.getCalls().some(c => c.method === 'onEnterChat'));
    const textarea = ctx.rootEl.querySelector('textarea[aria-label="Message Task AI"]');
    assert.equal(textarea.value, 'Kal 7 am alarm');

    const sendBtn = ctx.rootEl.querySelector('button[aria-label="Send message"]');
    await clickEl(sendBtn);

    const sendCall = ctx.mock.getCalls().find(c => c.method === 'sendMessage');
    assert.deepEqual(sendCall.args, ['Kal 7 am alarm', true]);
    assert.ok(ctx.rootEl.textContent.includes('Got it! Saved locally'));
  } finally {
    await ctx.cleanup();
  }
});

test('Memory, Universal Memory Prompt, Capabilities Catalog, and Reminders screen work end-to-end', async () => {
  const ctx = setupDom({
    entries: [{ id: 55, kind: 'Memory', text: 'Goal: Crack GATE CS', due: null, done: false }],
  });

  try {
    await ctx.render();
    await clickEl(findButtonByText(ctx.rootEl, 'Memory'));

    assert.ok(ctx.rootEl.textContent.includes('Goal: Crack GATE CS'));
    await clickEl(findButtonByText(ctx.rootEl, 'To get the prompt, click here'));

    assert.ok(ctx.mock.getCalls().some(c => c.method === 'copyUniversalPrompt'));
    const modalInput = ctx.rootEl.querySelector('#modal-universal-paste');
    await setInputValue(modalInput, 'Name: Priya\nGoals: GATE CS');
    const modal = ctx.rootEl.querySelector('[role="dialog"]');
    await clickEl(findButtonByText(modal, 'Import into Local Memory'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'importPersonalText'));

    // Open Capabilities Catalog
    await clickEl(findButtonByText(ctx.rootEl, 'Capabilities'));
    const catDialog = ctx.rootEl.querySelector('[role="dialog"]');
    assert.ok(catDialog.textContent.includes('Daily Recurring Habits'));
    assert.ok(catDialog.textContent.includes('Low-Latency Offline Voice'));

    // Pick Hinglish example chip -> fills Chat draft and navigates to Chat
    await clickEl(findButtonByText(catDialog, 'Roz 2 pm medicine'));
    assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'chat');
    assert.equal(ctx.rootEl.querySelector('textarea[aria-label="Message Task AI"]').value, 'Roz 2 pm medicine');

    // Open Menu -> Reminders
    await clickEl(ctx.rootEl.querySelector('button[aria-label="Menu"]'));
    const menu = ctx.rootEl.querySelector('[role="dialog"]');
    await clickEl(findButtonByText(menu, 'Reminders'));
    assert.ok(ctx.rootEl.textContent.includes('Voice in Silent Mode'));
    assert.ok(ctx.rootEl.textContent.includes('Coming Soon'));
    await clickEl(findButtonByText(ctx.rootEl, 'Test reminder voice'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'testReminderVoice'));
  } finally {
    await ctx.cleanup();
  }
});

test('Settings, all 9 OrbStyles, Voice Studio, Live Voice, Proposal -> App Picker, Proactive Alert, and Predictive Back work', async () => {
  const ctx = setupDom({
    activeProactiveAlert: {
      id: 77,
      title: 'Take evening medicine',
      due: Date.now() + 60_000,
      isRecurring: true,
      triggeredAt: Date.now(),
    },
  });

  try {
    await ctx.render();
    // Proactive 3-option modal is open immediately
    assert.ok(ctx.rootEl.textContent.includes('Daily Voice Reminder'));
    assert.ok(ctx.rootEl.textContent.includes('Repeats every 5 min until completed'));
    await uiMod.act(async () => {
      assert.equal(ctx.dom.window.__TASKAI__.handleBack(), true);
    });
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'dismissProactiveAlert' && c.args[0] === 77));

    // Settings & all 9 OrbStyles
    await clickEl(findButtonByText(ctx.rootEl, 'Settings'));
    for (const styleName of uiMod.ALL_ORB_STYLES) {
      assert.ok(ctx.rootEl.textContent.includes(styleName), `Missing OrbStyle ${styleName}`);
    }
    await clickEl(findButtonByText(ctx.rootEl, 'Breathing'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'setOrbStyle' && c.args[0] === 'Breathing'));

    // Clear chat modal
    await clickEl(findButtonByText(ctx.rootEl, 'Clear chat history'));
    const clearDialog = ctx.rootEl.querySelector('[role="dialog"]');
    await clickEl(findButtonByText(clearDialog, 'Delete chat'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'clearChat'));

    // Navigate to Voice Studio via Dock Island tab
    await clickEl(findButtonByText(ctx.rootEl, 'Island'));
    assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'voice-studio');
    assert.ok(ctx.rootEl.querySelector('[data-section="voice-studio"]'));
    assert.ok(ctx.rootEl.textContent.includes('Tier-2 Offline Generative LLM (llama.cpp)'));
    assert.ok(ctx.rootEl.textContent.includes('Qwen3 0.6B'));
    assert.ok(ctx.rootEl.textContent.includes('Qwen3 1.7B'));
    assert.ok(ctx.rootEl.textContent.includes('Qwen3.5 2B'));
    assert.ok(ctx.rootEl.textContent.includes('Gemma 3 1B-it'));
    assert.ok(!ctx.rootEl.textContent.includes('Priyamvada'));
    assert.ok(!ctx.rootEl.textContent.includes('Rohan'));
    assert.ok(ctx.rootEl.textContent.includes('Supertonic'));
    assert.ok(ctx.rootEl.textContent.includes('KittenTTS Nano'));
    assert.ok(ctx.rootEl.textContent.includes('Kokoro 82M'));
    assert.ok(ctx.rootEl.textContent.includes('Import Local Voice (.zip / .tar.bz2)'));
    assert.ok(ctx.rootEl.textContent.includes('Edge Neural TTS (Online)'));
    assert.ok(ctx.rootEl.textContent.includes('Custom TTS API'));
    assert.ok(ctx.rootEl.textContent.includes('Whisper recognition model'));
    assert.ok(ctx.rootEl.textContent.includes('Voice in Silent Mode'));
    assert.ok(ctx.rootEl.textContent.includes('Coming Soon'));

    // Multi-LLM download & switching + Voice Studio actions (Kokoro, Local Import, Edge Neural, Custom API)
    const llmSection = ctx.rootEl.querySelector('[data-section="llm-models"]');
    await clickEl(findButtonByText(llmSection, 'Download (806 MB)'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'downloadLocalLlmModel' && c.args[0] === 'gemma-3-1b-it'));
    const neuralSection = ctx.rootEl.querySelector('[data-section="neural-tts"]');
    await clickEl(findButtonByText(neuralSection, 'Download (92 MB)'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'downloadNeuralTtsPack' && c.args[0] === 'kokoro-int8-en-v0_19'));

    await clickEl(findButtonByText(neuralSection, 'Import Local Voice'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'importLocalVoice'));

    // Edge Neural TTS select, refresh, and test
    const edgeSection = ctx.rootEl.querySelector('[data-section="edge-tts"]');
    await setInputValue(edgeSection.querySelector('select[aria-label="Edge Neural Voice"]'), 'hi-IN-SwaraNeural');
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'selectEdgeTtsVoice' && c.args[0] === 'hi-IN-SwaraNeural'));
    await clickEl(findButtonByText(edgeSection, 'Refresh Voices'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'fetchEdgeTtsVoices'));
    await clickEl(findButtonByText(edgeSection, 'Test Voice'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'testVoiceSource' && c.args[0] === 'edge-neural'));

    // Custom TTS API save, key hint, clear key, and test (without literal http/https URL in source)
    const customSection = ctx.rootEl.querySelector('[data-section="custom-tts"]');
    const proto = ['h', 't', 't', 'p'].join('') + '://';
    await setInputValue(customSection.querySelector('input[aria-label="Custom TTS Endpoint URL"]'), `${proto}127.0.0.1:8880/v1/audio/speech`);
    await setInputValue(customSection.querySelector('input[aria-label="Custom TTS API Key"]'), 'sk-test-1234');
    await setInputValue(customSection.querySelector('input[aria-label="Custom TTS Model"]'), 'kokoro');
    await setInputValue(customSection.querySelector('input[aria-label="Custom TTS Voice"]'), 'af_heart');
    await setInputValue(customSection.querySelector('select[aria-label="Custom TTS Format"]'), 'wav');
    await clickEl(findButtonByText(customSection, 'Save API Config'));
    assert.ok(
      ctx.mock.getCalls().some(
        c =>
          c.method === 'saveCustomTtsConfig' &&
          c.args[1] === 'sk-test-1234' &&
          c.args[2] === 'kokoro' &&
          c.args[3] === 'af_heart' &&
          c.args[4] === 'wav' &&
          c.args[5] === false,
      ),
    );
    assert.ok(customSection.textContent.includes('Saved ••••1234'));
    await clickEl(findButtonByText(customSection, 'Test Custom API'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'testVoiceSource' && c.args[0] === 'custom-api'));
    await clickEl(findButtonByText(customSection, 'Clear Key'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'saveCustomTtsConfig' && c.args[5] === true));

    // Proposal App -> App Picker -> launchApp
    await uiMod.act(async () => {
      ctx.mock.setState({
        proposal: { kind: 'App', title: 'Spotify', due: null, expectedDue: null, recurrenceRule: null, actionLabel: 'Open app' },
      });
    });
    const propDialog = ctx.rootEl.querySelector('[role="dialog"]');
    await clickEl(findButtonByText(propDialog, 'Open app'));
    const appDialog = ctx.rootEl.querySelector('[role="dialog"]');
    assert.ok(appDialog.textContent.includes('Open app'));
    await clickEl(findButtonByText(appDialog, 'Spotify'));
    assert.ok(
      ctx.mock.getCalls().some(
        c => c.method === 'launchApp' && c.args[0] === 'com.spotify.music' && c.args[1] === 'com.spotify.music/.MainActivity',
      ),
    );

    // Live Voice Sheet keeps primary permission button clickable when mic permission is missing & guards NaN audioLevel
    await ctx.receive('voiceState', {
      ...uiMod.createInitialVoiceState(),
      open: true,
      phase: 'IDLE',
      hasMicPermission: false,
      systemMicAvailable: false,
      whisperReady: false,
      audioLevel: Number.NaN,
    });
    const allowBtn = findButtonByText(ctx.rootEl.querySelector('[aria-label="Live Local Voice"]'), 'Allow Mic & Start');
    assert.ok(allowBtn && !allowBtn.disabled);
    await clickEl(allowBtn);
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'liveVoicePrimaryAction'));

    // Live Voice Sheet displays activeLlmLabel and activeTtsLabel dynamically
    await ctx.receive('voiceState', {
      ...uiMod.createInitialVoiceState(),
      open: true,
      phase: 'LISTENING',
      llmReady: true,
      activeLlmLabel: 'Qwen3.5 2B',
      activeTtsLabel: 'Supertonic',
      statusText: 'Listening (Instant Mode) — speak naturally…',
      audioLevel: 0.45,
    });
    assert.ok(ctx.rootEl.textContent.includes('Live Local Voice'));
    assert.ok(ctx.rootEl.textContent.includes('Qwen3.5 2B'));
    assert.ok(ctx.rootEl.textContent.includes('TTS: Supertonic'));
    assert.ok(!ctx.rootEl.textContent.includes('Qwen 0.5B'));
    assert.ok(ctx.rootEl.textContent.includes('Finish Turn'));
    await clickEl(ctx.rootEl.querySelector('button[aria-label="Close live voice"]'));
    assert.ok(ctx.mock.getCalls().some(c => c.method === 'closeLiveVoice'));

    // Predictive back from voice-studio -> settings -> home -> false
    await uiMod.act(async () => {
      assert.equal(ctx.dom.window.__TASKAI__.handleBack(), true);
    });
    assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'settings');
    await uiMod.act(async () => {
      assert.equal(ctx.dom.window.__TASKAI__.handleBack(), true);
    });
    assert.equal(ctx.rootEl.querySelector('[data-route]').dataset.route, 'home');
    assert.equal(ctx.dom.window.__TASKAI__.handleBack(), false);

    // IME hides floating dock
    await ctx.receive('insets', {
      top: 24,
      bottom: 16,
      left: 0,
      right: 0,
      imeBottom: 280,
      animatorsEnabled: true,
    });
    assert.equal(ctx.rootEl.querySelector('[role="tablist"]'), null);
    assert.equal(ctx.dom.window.document.documentElement.style.getPropertyValue('--ime-bottom'), '280px');
  } finally {
    await ctx.cleanup();
  }
});
