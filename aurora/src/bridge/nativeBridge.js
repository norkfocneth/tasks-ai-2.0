/**
 * TaskAI WebView <-> Kotlin Bridge (`window.TaskAiNative` + `window.__TASKAI__`).
 * Includes a deterministic in-memory mock adapter for Node/jsdom tests and standalone previews.
 */

export const ALL_ORB_STYLES = [
  'Working',
  'Searching',
  'Solving',
  'Listening',
  'Connecting',
  'Weaving',
  'Composing',
  'Breathing',
  'Shaping',
];

export const UNIVERSAL_MEMORY_PROMPT =
  'Summarize everything you know about me from our past chats into this exact structured format with zero extra commentary or fluff:\n' +
  'Name: <my name or nickname>\n' +
  'Language & Style: <languages I use (e.g., Hinglish, English, Hindi), tone, reply length preference, slang>\n' +
  'Studies/Work: <degree, branch, job, current projects, subjects>\n' +
  'Goals: <career, exam, fitness, or personal targets>\n' +
  'Daily Routine: <wake/sleep times, study/work hours, recurring habits>\n' +
  'Preferences: <likes, dislikes, preferred study methods, aliases/shortcuts>\n' +
  'Challenges: <tough subjects, blockers, distractions, weak areas>';

export const DEFAULT_CAPABILITY_CATALOG = [
  {
    id: 'daily_recurring',
    title: 'Daily Recurring Habits',
    summary:
      'Schedules daily spoken voice reminders that repeat every day at your exact wall-clock time and roll forward automatically when marked done.',
    examplesEn: [
      '2:00 PM daily medicine',
      'Remind me every day at 8:00 AM for walk',
      'Daily 9:00 PM journal',
    ],
    examplesHi: [
      'Roz 2 pm medicine',
      'Har roz subah 8 baje walk',
      'Rozana raat 10 baje revision yaad dila do',
    ],
  },
  {
    id: 'one_time_errands',
    title: 'One-Time Errands',
    summary:
      'Captures quick bare time-and-task errands or natural spoken reminders without requiring rigid command prefixes.',
    examplesEn: [
      '4:00 PM spiral binding',
      'Set reminder for courier pickup at 6 PM',
      'Remind me in 20 minutes to stretch',
    ],
    examplesHi: [
      'Aaj shaam 5 baje courier pickup yaad dila do',
      'Kal 4 pm notebook print',
      '15 minute baad paani peene ka reminder laga do',
    ],
  },
  {
    id: 'advance_events',
    title: 'Advance Multi-Day Events',
    summary:
      'Tracks exams, assignments, and hackathons with venue/location preserved and schedules advance voice alerts 10d, 5d, 2d, and 1d before the deadline.',
    examplesEn: [
      'My GATE exam is 1 month away at IIT Delhi',
      'DBMS exam in 30 days at LH-1',
      'OS Exam 15/04/2026 9:30 AM | Main Hall',
    ],
    examplesHi: [
      'Kal subah 7 baje mera DBMS exam hai in Room 204',
      'Assignment ek mahine baad submit karna hai',
      'Parso 10 am OS paper hai',
    ],
  },
  {
    id: 'voice_alarms_followups',
    title: 'Voice Alarms & 5-Min Follow-Ups',
    summary:
      'Speaks reminders proactively with 3 quick options (Done · Thank you, Snooze 5 min, Pick time) and repeats every 5 minutes until completed or confirmed verbally.',
    examplesEn: [
      'Set an alarm for tomorrow at 6:30 AM',
      'Done / Thank you (to complete an active reminder)',
      'Move alarm 20 minutes later',
    ],
    examplesHi: [
      'Kal subah 6:30 baje alarm laga do',
      'Ho gaya / Le li / Band karo (active reminder stop karne ke liye)',
      'Usko 20 minute baad kar do',
    ],
  },
  {
    id: 'offline_ocr',
    title: 'Offline OCR & Datesheets',
    summary:
      'Scans exam datesheets, timetables, and notices from photos or PDFs 100% on-device with zero cloud upload.',
    examplesEn: [
      'Attach a datesheet photo to extract all exam dates',
      'Paste multi-line schedule: DBMS 12/03/2026 9am | Room 204',
    ],
    examplesHi: [
      'Datesheet ki photo bhej kar saare exams save karo',
      'Text paste karo aur Aaj ka Brief mein schedule lock karo',
    ],
  },
  {
    id: 'app_launch_share',
    title: 'App Launch & Share Capture',
    summary:
      'Opens installed apps with typo-tolerant Hinglish voice matching, searches YouTube, and captures deadlines shared from other apps.',
    examplesEn: [
      'Open Spotify',
      'Search binary trees on YouTube',
      'Share a WhatsApp notice or screenshot directly to TaskAI',
    ],
    examplesHi: [
      'WhatsApp kholo',
      'YouTube pe DBMS normalization search karo',
      'Screenshot share karke deadline auto-capture karo',
    ],
  },
  {
    id: 'local_memory_import',
    title: 'Local Memory & Universal Import',
    summary:
      'Learns your name, goals, routines, aliases, and study habits locally in AES-256 encrypted storage, with a one-click Universal Memory Prompt for external AI summaries.',
    examplesEn: [
      'Remember my goal is cracking GATE CS',
      'What do you remember about me?',
      'Use "To get the prompt, click here" to import ChatGPT/Gemini/Claude summaries',
    ],
    examplesHi: [
      'Mera naam Priya hai aur DS matlab Data Structures',
      'Mere baare mein kya yaad hai?',
      'Meri working style aur habits kaisi hai?',
    ],
  },
  {
    id: 'offline_voice',
    title: 'Low-Latency Offline Voice',
    summary:
      'Runs fast local voice conversations with instant barge-in interruption, clause-streamed Hinglish/English TTS, and zero cloud dependency.',
    examplesEn: [
      'Tap Live voice conversation for hands-free local chat',
      'Interrupt anytime mid-sentence to steer the conversation',
    ],
    examplesHi: [
      'Live voice mode mein seedha Hinglish ya English mein baat karo',
      'Bolte waqt beech mein rok kar naya sawal ya reminder bolo',
    ],
  },
];

export const DEFAULT_WHISPER_MODELS = [
  { id: 'hinglish-swift-q5_1', sizeLabel: '57 MiB · Hinglish Fast', englishOnly: true },
  { id: 'tiny', sizeLabel: '75 MiB', englishOnly: false },
  { id: 'tiny.en', sizeLabel: '75 MiB', englishOnly: true },
  { id: 'base', sizeLabel: '142 MiB', englishOnly: false },
  { id: 'base.en', sizeLabel: '142 MiB', englishOnly: true },
  { id: 'small', sizeLabel: '466 MiB', englishOnly: false },
  { id: 'small.en', sizeLabel: '466 MiB', englishOnly: true },
  { id: 'medium', sizeLabel: '1.5 GiB', englishOnly: false },
];

export const DEFAULT_LLM_MODELS = [
  {
    id: 'qwen3-0.6b',
    displayName: 'Qwen3 0.6B (Fast · Non-Thinking)',
    tier: 'Standard',
    sizeLabel: '397 MB',
    downloaded: false,
    active: true,
  },
  {
    id: 'qwen3-1.7b',
    displayName: 'Qwen3 1.7B (Balanced · Fast)',
    tier: 'Balanced',
    sizeLabel: '1.11 GB',
    downloaded: false,
    active: false,
  },
  {
    id: 'qwen3.5-2b',
    displayName: 'Qwen3.5 2B (Smart · Non-Thinking)',
    tier: 'Pro',
    sizeLabel: '1.28 GB',
    downloaded: false,
    active: false,
  },
  {
    id: 'gemma-3-1b-it',
    displayName: 'Gemma 3 1B-it (High Quality)',
    tier: 'High',
    sizeLabel: '806 MB',
    downloaded: false,
    active: false,
  },
  {
    id: 'custom',
    displayName: 'Custom Hinglish GGUF',
    tier: 'Custom',
    sizeLabel: 'Local file',
    downloaded: false,
    active: false,
  },
];

export const DEFAULT_NEURAL_TTS_PACKS = [
  {
    id: 'supertonic-3-tts-int8',
    displayName: 'Supertonic · Fast Multilingual Neural',
    language: 'en',
    sizeLabel: '123 MB',
    downloaded: false,
    active: false,
    imported: false,
  },
  {
    id: 'kitten-nano-en-v0_8-int8',
    displayName: 'KittenTTS Nano · Ultra-Light Neural',
    language: 'en',
    sizeLabel: '30 MB',
    downloaded: false,
    active: false,
    imported: false,
  },
  {
    id: 'kokoro-int8-en-v0_19',
    displayName: 'Kokoro 82M · Natural English Neural',
    language: 'en',
    sizeLabel: '92 MB',
    downloaded: false,
    active: false,
    imported: false,
  },
];

export const DEFAULT_EDGE_VOICES = [
  { name: 'en-IN-NeerjaNeural', displayName: 'Neerja · Indian English (Female)', locale: 'en-IN' },
  { name: 'en-IN-PrabhatNeural', displayName: 'Prabhat · Indian English (Male)', locale: 'en-IN' },
  { name: 'hi-IN-SwaraNeural', displayName: 'Swara · Hindi (Female)', locale: 'hi-IN' },
  { name: 'hi-IN-MadhurNeural', displayName: 'Madhur · Hindi (Male)', locale: 'hi-IN' },
  { name: 'en-US-EmmaMultilingualNeural', displayName: 'Emma · Multilingual (Female)', locale: 'en-US' },
  { name: 'en-US-AriaNeural', displayName: 'Aria · US English (Female)', locale: 'en-US' },
  { name: 'en-US-GuyNeural', displayName: 'Guy · US English (Male)', locale: 'en-US' },
  { name: 'en-GB-SoniaNeural', displayName: 'Sonia · UK English (Female)', locale: 'en-GB' },
];

function llmLabelForId(modelId) {
  if (modelId === 'qwen3-1.7b') return 'Qwen3 1.7B';
  if (modelId === 'qwen3.5-2b') return 'Qwen3.5 2B';
  if (modelId === 'gemma-3-1b-it') return 'Gemma 3 1B';
  if (modelId === 'custom') return 'Custom GGUF';
  return 'Qwen3 0.6B';
}

export function createInitialWebState(overrides = {}) {
  const now = Date.now();
  return {
    night: false,
    orbStyle: 'Listening',
    allOrbStyles: ALL_ORB_STYLES,
    busy: false,
    userName: null,
    latestMood: 'NEUTRAL',
    latestSentPromptId: null,
    outgoingPrompt: null,
    entries: [],
    capturedCommits: [],
    guardianStats: { capturesFound: 0, capturesLocked: 0 },
    localStyle: {
      friendly: true,
      length: 'short',
      address: '',
      tone: 'friendly',
      customPrompt: '',
      styleSignature: '',
    },
    styleLearning: true,
    universalMemoryPrompt: UNIVERSAL_MEMORY_PROMPT,
    capabilityCatalog: DEFAULT_CAPABILITY_CATALOG,
    selectedPhotos: [],
    proposal: null,
    sheet: null,
    activeProactiveAlert: null,
    rescheduleTargetId: null,
    exactAlarmNeeded: false,
    readingMessageId: null,
    settings: {
      sttSummary: 'Instant System Mic',
      ttsSummary: 'Fast Built-In Phone Voice (Hindi/English)',
      brainSummary: 'Encrypted Local Offline Brain',
      canScheduleExact: true,
      notificationsEnabled: true,
      batteryOptimizationUnrestricted: true,
      overlayGranted: false,
      islandActive: false,
      islandStatus: '',
      islandOffset: 0,
      islandWidth: 112,
      islandSpeakReply: false,
      islandAutoAlarms: false,
      islandLiveLoop: false,
      islandBargeIn: false,
      selectedWhisperId: 'hinglish-swift-q5_1',
      whisperReady: false,
      whisperDownloading: false,
      whisperProgress: 0,
      whisperModels: DEFAULT_WHISPER_MODELS,
      llmNativeReady: true,
      llmDownloaded: false,
      llmCustomImported: false,
      llmEnabled: true,
      llmDownloading: false,
      llmProgress: 0,
      llmStatus: '',
      llmSizeLabel: '397 MB',
      selectedLlmModelId: 'qwen3-0.6b',
      llmDownloadingModelId: '',
      llmModels: DEFAULT_LLM_MODELS.map(m => ({ ...m })),
      selectedNeuralTtsId: 'auto',
      neuralTtsDownloading: false,
      neuralTtsDownloadingId: '',
      neuralTtsProgress: 0,
      neuralTtsStatus: '',
      neuralTtsPacks: DEFAULT_NEURAL_TTS_PACKS.map(p => ({ ...p })),
      edgeTtsVoice: 'en-IN-NeerjaNeural',
      edgeTtsVoices: DEFAULT_EDGE_VOICES.map(v => ({ ...v })),
      customTtsEndpoint: '',
      customTtsModel: 'tts-1',
      customTtsVoice: 'alloy',
      customTtsFormat: 'mp3',
      customTtsHasApiKey: false,
      customTtsKeyHint: '',
      ttsSpeed: 1.06,
      ttsSelectedVoice: '',
      reminderPlaybackResult: '',
    },
    ...overrides,
  };
}

export function createInitialVoiceState(overrides = {}) {
  return {
    open: false,
    phase: 'IDLE',
    statusText: 'Warming up local voice engine…',
    audioLevel: 0,
    lastUserText: '',
    lastReplyText: '',
    partialText: '',
    hasMicPermission: true,
    systemMicAvailable: true,
    whisperReady: false,
    selectedWhisperId: 'hinglish-swift-q5_1',
    instantMic: true,
    autoLoop: true,
    bargeIn: false,
    llmReady: false,
    activeLlmLabel: 'Qwen3 0.6B',
    activeTtsLabel: 'System TTS',
    downloadingWhisper: false,
    whisperProgress: 0,
    ...overrides,
  };
}

export function createInitialInsets(overrides = {}) {
  return {
    top: 0,
    bottom: 0,
    left: 0,
    right: 0,
    imeBottom: 0,
    animatorsEnabled: true,
    ...overrides,
  };
}

/**
 * Creates a standalone in-memory mock `TaskAiNative` bridge for Node/jsdom tests
 * and browser previews without Android WebView.
 */
export function createMockNativeBridge(initialState = {}, initialVoice = {}) {
  const calls = [];
  let nextId = 100;
  let noticeCounter = 1;
  let state = createInitialWebState(initialState);
  let voiceState = createInitialVoiceState(initialVoice);
  let apps = [
    { label: 'Spotify', packageName: 'com.spotify.music', component: 'com.spotify.music/.MainActivity' },
    { label: 'WhatsApp', packageName: 'com.whatsapp', component: 'com.whatsapp/.Main' },
    { label: 'Clock', packageName: 'com.google.android.deskclock', component: 'com.google.android.deskclock/.DeskClock' },
  ];
  let ttsVoices = [
    { name: 'en-in-x-ene-local', language: 'en-IN', displayName: 'English (India) · Offline' },
    { name: 'hi-in-x-hia-local', language: 'hi-IN', displayName: 'Hindi (India) · Offline' },
  ];

  const emit = (type, payload) => {
    if (typeof window !== 'undefined' && window.__TASKAI__?.receive) {
      window.__TASKAI__.receive(type, JSON.stringify(payload));
    }
  };

  const pushState = () => emit('state', state);
  const pushVoice = () => emit('voiceState', voiceState);
  const pushNotice = message => emit('notice', { message, id: noticeCounter++ });

  const record = (method, ...args) => {
    calls.push({ method, args });
  };

  const api = {
    getCalls: () => calls,
    clearCalls: () => {
      calls.length = 0;
    },
    getState: () => state,
    setState: updater => {
      state = typeof updater === 'function' ? updater(state) : { ...state, ...updater };
      pushState();
    },
    onUiReady() {
      record('onUiReady');
      pushState();
      pushVoice();
      emit('apps', apps);
      emit('ttsVoices', ttsVoices);
    },
    setCanGoBack(canGoBack) {
      record('setCanGoBack', Boolean(canGoBack));
    },
    exitApp() {
      record('exitApp');
    },
    setNight(enabled) {
      record('setNight', Boolean(enabled));
      state = { ...state, night: Boolean(enabled) };
      pushState();
    },
    setOrbStyle(styleName) {
      record('setOrbStyle', styleName);
      state = { ...state, orbStyle: styleName };
      pushState();
    },
    openExternalUrl(url) {
      record('openExternalUrl', url);
    },
    onEnterChat() {
      record('onEnterChat');
    },
    sendMessage(text, speakReply) {
      record('sendMessage', text, Boolean(speakReply));
      const promptId = nextId++;
      const replyId = nextId++;
      const clean = String(text || '').trim();
      if (!clean && state.selectedPhotos.length === 0) return;
      state = {
        ...state,
        latestSentPromptId: promptId,
        entries: [
          ...state.entries,
          { id: promptId, kind: 'You', text: clean || '[Attached photos]', due: null, done: false },
          {
            id: replyId,
            kind: 'Assistant',
            text: `Got it! Saved locally: "${clean || 'Photo OCR'}"${speakReply ? ' (speaking reply)' : ''}.`,
            due: null,
            done: false,
          },
        ],
        selectedPhotos: [],
      };
      pushState();
    },
    pickImages() {
      record('pickImages');
    },
    removePhoto(uriString) {
      record('removePhoto', uriString);
      state = {
        ...state,
        selectedPhotos: state.selectedPhotos.filter(p => p.uri !== uriString),
      };
      pushState();
    },
    clearChat() {
      record('clearChat');
      state = {
        ...state,
        entries: state.entries.filter(e => e.kind !== 'You' && e.kind !== 'Assistant'),
      };
      pushState();
      pushNotice('Chat history cleared.');
    },
    readAloudToggle(entryId) {
      record('readAloudToggle', entryId);
      state = {
        ...state,
        readingMessageId: state.readingMessageId === entryId ? null : entryId,
      };
      pushState();
    },
    rememberMessage(text) {
      record('rememberMessage', text);
      state = {
        ...state,
        entries: [...state.entries, { id: nextId++, kind: 'Memory', text, due: null, done: false }],
      };
      pushState();
      pushNotice('Saved to encrypted memory.');
    },
    addQuickEntry(kind, title, dueMillis, recurrenceRule) {
      record('addQuickEntry', kind, title, dueMillis, recurrenceRule);
      const id = nextId++;
      state = {
        ...state,
        entries: [
          ...state.entries,
          {
            id,
            kind,
            text: title,
            due: dueMillis >= 0 ? dueMillis : null,
            done: false,
            outcome: null,
            recurrenceRule: recurrenceRule || null,
            lastTriggeredAt: null,
            countdown: dueMillis >= 0 ? 'Upcoming' : null,
            advice: null,
          },
        ],
      };
      pushState();
      pushNotice(`${kind} saved.`);
    },
    completeEntry(entryId) {
      record('completeEntry', entryId);
      state = {
        ...state,
        entries: state.entries.map(e => {
          if (e.id !== entryId) return e;
          if (e.recurrenceRule === 'DAILY' && e.due) {
            return { ...e, due: e.due + 86_400_000, done: false, lastTriggeredAt: null };
          }
          return { ...e, done: true, outcome: e.kind === 'Hackathon' ? 'Registered' : 'Done' };
        }),
        activeProactiveAlert:
          state.activeProactiveAlert?.id === entryId ? null : state.activeProactiveAlert,
      };
      pushState();
    },
    skipEntry(entryId) {
      record('skipEntry', entryId);
      state = {
        ...state,
        entries: state.entries.map(e => (e.id === entryId ? { ...e, done: true, outcome: 'Skipped' } : e)),
      };
      pushState();
    },
    snoozeSpoken(entryId) {
      record('snoozeSpoken', entryId);
      const nextDue = Date.now() + 300_000;
      state = {
        ...state,
        entries: state.entries.map(e => (e.id === entryId ? { ...e, due: nextDue } : e)),
        activeProactiveAlert:
          state.activeProactiveAlert?.id === entryId ? null : state.activeProactiveAlert,
      };
      pushState();
    },
    rescheduleSpoken(entryId, dueMillis) {
      record('rescheduleSpoken', entryId, dueMillis);
      state = {
        ...state,
        entries: state.entries.map(e => (e.id === entryId ? { ...e, due: dueMillis } : e)),
        rescheduleTargetId: null,
        activeProactiveAlert:
          state.activeProactiveAlert?.id === entryId ? null : state.activeProactiveAlert,
      };
      pushState();
    },
    dismissProactiveAlert(entryId) {
      record('dismissProactiveAlert', entryId);
      if (state.activeProactiveAlert?.id === entryId) {
        state = { ...state, activeProactiveAlert: null };
        pushState();
      }
    },
    clearRescheduleRequest() {
      record('clearRescheduleRequest');
      if (state.rescheduleTargetId !== null) {
        state = { ...state, rescheduleTargetId: null };
        pushState();
      }
    },
    setSystemAlarm(hour, minute, label) {
      record('setSystemAlarm', hour, minute, label);
      pushNotice(`Clock alarm requested for ${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')}`);
    },
    confirmProposal() {
      record('confirmProposal');
      const p = state.proposal;
      if (p) {
        if (p.kind === 'App') {
          state = { ...state, proposal: null };
          pushState();
          emit('navigate', { openDialog: 'app-picker', query: p.title });
          emit('apps', apps);
          return;
        }
        state = {
          ...state,
          proposal: null,
          entries: [
            ...state.entries,
            {
              id: nextId++,
              kind: p.kind,
              text: p.title,
              due: p.due ?? null,
              done: false,
              recurrenceRule: p.recurrenceRule ?? null,
            },
          ],
        };
        pushState();
      }
    },
    dismissProposal() {
      record('dismissProposal');
      state = { ...state, proposal: null };
      pushState();
    },
    openDatesheet(kind, initialText) {
      record('openDatesheet', kind, initialText);
      state = {
        ...state,
        sheet: {
          raw: initialText || '',
          kind: kind || 'Exam',
          parsedCount: 0,
          skippedCount: 0,
          items: [],
        },
      };
      pushState();
    },
    updateSheet(text, kind) {
      record('updateSheet', text, kind);
      const lines = String(text || '')
        .split('\n')
        .map(s => s.trim())
        .filter(Boolean);
      const items = lines.map(line => ({
        kind: kind || 'Exam',
        title: line,
        due: Date.now() + 86_400_000 * 5,
      }));
      state = {
        ...state,
        sheet: {
          raw: text,
          kind: kind || 'Exam',
          parsedCount: items.length,
          skippedCount: 0,
          items,
        },
      };
      pushState();
    },
    pickDatesheetFile() {
      record('pickDatesheetFile');
    },
    saveSheet() {
      record('saveSheet');
      const items = state.sheet?.items || [];
      const created = items.map(item => ({
        id: nextId++,
        kind: item.kind,
        text: item.title,
        due: item.due,
        done: false,
        countdown: '5 din',
      }));
      state = {
        ...state,
        sheet: null,
        entries: [...state.entries, ...created],
      };
      pushState();
      pushNotice(`Saved ${created.length} deadlines.`);
    },
    closeSheet() {
      record('closeSheet');
      state = { ...state, sheet: null };
      pushState();
    },
    lockCaptured(id) {
      record('lockCaptured', id);
      const target = state.capturedCommits.find(c => c.id === id);
      state = {
        ...state,
        capturedCommits: state.capturedCommits.filter(c => c.id !== id),
        guardianStats: {
          ...state.guardianStats,
          capturesLocked: (state.guardianStats?.capturesLocked || 0) + (target ? 1 : 0),
        },
        entries: target
          ? [
              ...state.entries,
              {
                id: nextId++,
                kind: target.suggestedKind || 'Task',
                text: target.title,
                due: target.dueMillis ?? null,
                done: false,
              },
            ]
          : state.entries,
      };
      pushState();
    },
    dismissCaptured(id) {
      record('dismissCaptured', id);
      state = {
        ...state,
        capturedCommits: state.capturedCommits.filter(c => c.id !== id),
      };
      pushState();
    },
    setStyleLearning(enabled) {
      record('setStyleLearning', Boolean(enabled));
      state = { ...state, styleLearning: Boolean(enabled) };
      pushState();
    },
    saveCustomPrompt(prompt) {
      record('saveCustomPrompt', prompt);
      state = {
        ...state,
        localStyle: { ...state.localStyle, customPrompt: prompt },
      };
      pushState();
      pushNotice('Style prompt saved.');
    },
    resetLocalStyle() {
      record('resetLocalStyle');
      state = {
        ...state,
        localStyle: {
          friendly: false,
          length: '',
          address: '',
          tone: 'neutral',
          customPrompt: '',
          styleSignature: '',
        },
      };
      pushState();
      pushNotice('Learned style reset.');
    },
    copyUniversalPrompt() {
      record('copyUniversalPrompt');
      pushNotice('Universal memory prompt copied! Paste it into any AI, then paste its summary below.');
    },
    importPersonalText(raw) {
      record('importPersonalText', raw);
      const text = String(raw || '').trim();
      if (!text) return;
      state = {
        ...state,
        entries: [
          ...state.entries,
          { id: nextId++, kind: 'Memory', text: `Imported summary: ${text.slice(0, 120)}`, due: null, done: false },
        ],
      };
      pushState();
      pushNotice('Imported personal memory locally.');
    },
    importChatFile() {
      record('importChatFile');
    },
    learnAboutMe(response) {
      record('learnAboutMe', response);
      state = {
        ...state,
        entries: [...state.entries, { id: nextId++, kind: 'Profile', text: response, due: null, done: false }],
      };
      pushState();
      pushNotice('Saved personalized notes.');
    },
    rememberNote(text) {
      record('rememberNote', text);
      state = {
        ...state,
        entries: [...state.entries, { id: nextId++, kind: 'Memory', text, due: null, done: false }],
      };
      pushState();
      pushNotice('Memory saved.');
    },
    forgetMemory(entryId) {
      record('forgetMemory', entryId);
      state = {
        ...state,
        entries: state.entries.filter(e => e.id !== entryId),
      };
      pushState();
    },
    openLiveVoice() {
      record('openLiveVoice');
      voiceState = { ...voiceState, open: true, phase: 'LISTENING', statusText: 'Listening (Instant Mode) — speak naturally…' };
      pushVoice();
    },
    closeLiveVoice() {
      record('closeLiveVoice');
      voiceState = { ...voiceState, open: false, phase: 'IDLE', audioLevel: 0 };
      pushVoice();
    },
    liveVoicePrimaryAction() {
      record('liveVoicePrimaryAction');
      voiceState = {
        ...voiceState,
        phase: voiceState.phase === 'IDLE' ? 'LISTENING' : 'IDLE',
      };
      pushVoice();
    },
    liveVoiceEndSession() {
      record('liveVoiceEndSession');
      voiceState = { ...voiceState, phase: 'IDLE', statusText: 'Live voice ended.', audioLevel: 0 };
      pushVoice();
    },
    liveVoiceSystemDictate() {
      record('liveVoiceSystemDictate');
    },
    liveVoiceDownloadWhisper() {
      record('liveVoiceDownloadWhisper');
      voiceState = { ...voiceState, whisperReady: true };
      state = { ...state, settings: { ...state.settings, whisperReady: true } };
      pushVoice();
      pushState();
    },
    liveVoiceSetInstantMic(enabled) {
      record('liveVoiceSetInstantMic', Boolean(enabled));
      voiceState = { ...voiceState, instantMic: Boolean(enabled) };
      pushVoice();
    },
    liveVoiceSetAutoLoop(enabled) {
      record('liveVoiceSetAutoLoop', Boolean(enabled));
      voiceState = { ...voiceState, autoLoop: Boolean(enabled) };
      pushVoice();
    },
    liveVoiceSetBargeIn(enabled) {
      record('liveVoiceSetBargeIn', Boolean(enabled));
      voiceState = { ...voiceState, bargeIn: Boolean(enabled) };
      pushVoice();
    },
    testReminderVoice() {
      record('testReminderVoice');
      state = {
        ...state,
        settings: { ...state.settings, reminderPlaybackResult: 'Spoke sample reminder on media stream.' },
      };
      pushState();
    },
    requestExactAlarmPermission() {
      record('requestExactAlarmPermission');
    },
    requestNotificationPermission() {
      record('requestNotificationPermission');
    },
    requestBatteryOptimizationPermission() {
      record('requestBatteryOptimizationPermission');
      state = {
        ...state,
        settings: { ...state.settings, batteryOptimizationUnrestricted: true },
      };
      pushState();
    },
    openNotificationSettings() {
      record('openNotificationSettings');
    },
    requestOverlayPermission() {
      record('requestOverlayPermission');
    },
    setIslandEnabled(enabled) {
      record('setIslandEnabled', Boolean(enabled));
      state = { ...state, settings: { ...state.settings, islandActive: Boolean(enabled) } };
      pushState();
    },
    setIslandOffset(dp) {
      record('setIslandOffset', Number(dp));
      state = { ...state, settings: { ...state.settings, islandOffset: Number(dp) } };
      pushState();
    },
    setIslandWidth(dp) {
      record('setIslandWidth', Number(dp));
      state = { ...state, settings: { ...state.settings, islandWidth: Number(dp) } };
      pushState();
    },
    setIslandSpeakReply(enabled) {
      record('setIslandSpeakReply', Boolean(enabled));
      state = { ...state, settings: { ...state.settings, islandSpeakReply: Boolean(enabled) } };
      pushState();
    },
    setIslandAutoAlarms(enabled) {
      record('setIslandAutoAlarms', Boolean(enabled));
      state = { ...state, settings: { ...state.settings, islandAutoAlarms: Boolean(enabled) } };
      pushState();
    },
    setIslandLiveLoop(enabled) {
      record('setIslandLiveLoop', Boolean(enabled));
      state = { ...state, settings: { ...state.settings, islandLiveLoop: Boolean(enabled) } };
      pushState();
    },
    setIslandBargeIn(enabled) {
      record('setIslandBargeIn', Boolean(enabled));
      state = { ...state, settings: { ...state.settings, islandBargeIn: Boolean(enabled) } };
      pushState();
    },
    selectWhisperModel(modelId) {
      record('selectWhisperModel', modelId);
      state = { ...state, settings: { ...state.settings, selectedWhisperId: modelId } };
      pushState();
    },
    downloadWhisperModel() {
      record('downloadWhisperModel');
      state = { ...state, settings: { ...state.settings, whisperReady: true, whisperProgress: 100 } };
      pushState();
    },
    tryIslandVoice() {
      record('tryIslandVoice');
    },
    setLocalLlmEnabled(enabled) {
      record('setLocalLlmEnabled', Boolean(enabled));
      state = { ...state, settings: { ...state.settings, llmEnabled: Boolean(enabled) } };
      pushState();
    },
    selectLocalLlmModel(modelId) {
      record('selectLocalLlmModel', modelId);
      const models = (state.settings?.llmModels || DEFAULT_LLM_MODELS).map(m => ({
        ...m,
        active: m.id === modelId,
      }));
      const selected = models.find(m => m.id === modelId);
      const activeLlmLabel = llmLabelForId(modelId);
      state = {
        ...state,
        settings: {
          ...state.settings,
          selectedLlmModelId: modelId,
          llmModels: models,
          llmSizeLabel: selected?.sizeLabel || state.settings.llmSizeLabel,
          llmStatus: `Selected ${activeLlmLabel} offline.`,
        },
      };
      voiceState = { ...voiceState, activeLlmLabel };
      pushState();
      pushVoice();
    },
    downloadLocalLlmModel(modelId) {
      record('downloadLocalLlmModel', modelId);
      const targetId = modelId || state.settings?.selectedLlmModelId || 'qwen3-0.6b';
      const models = (state.settings?.llmModels || DEFAULT_LLM_MODELS).map(m => ({
        ...m,
        downloaded: m.id === targetId ? true : m.downloaded,
        active: m.id === targetId,
      }));
      const selected = models.find(m => m.id === targetId);
      const activeLlmLabel = llmLabelForId(targetId);
      state = {
        ...state,
        settings: {
          ...state.settings,
          selectedLlmModelId: targetId,
          llmModels: models,
          llmDownloaded: true,
          llmEnabled: true,
          llmDownloading: false,
          llmDownloadingModelId: '',
          llmProgress: 100,
          llmSizeLabel: selected?.sizeLabel || '397 MB',
          llmStatus: `${activeLlmLabel} ready offline!`,
        },
      };
      voiceState = { ...voiceState, llmReady: true, activeLlmLabel };
      pushState();
      pushVoice();
    },
    cancelLocalLlmDownload() {
      record('cancelLocalLlmDownload');
      state = {
        ...state,
        settings: {
          ...state.settings,
          llmDownloading: false,
          llmDownloadingModelId: '',
          llmProgress: 0,
          llmStatus: 'LLM download cancelled.',
        },
      };
      pushState();
    },
    removeLocalLlmModel(modelId) {
      record('removeLocalLlmModel', modelId);
      const targetId = modelId || state.settings?.selectedLlmModelId || 'qwen3-0.6b';
      let models = (state.settings?.llmModels || DEFAULT_LLM_MODELS).map(m =>
        m.id === targetId ? { ...m, downloaded: false, active: false } : m,
      );
      const remaining = models.find(m => m.downloaded);
      const nextSelected = remaining ? remaining.id : 'qwen3-0.6b';
      models = models.map(m => ({ ...m, active: m.id === nextSelected }));
      const activeLlmLabel = llmLabelForId(nextSelected);
      state = {
        ...state,
        settings: {
          ...state.settings,
          selectedLlmModelId: nextSelected,
          llmModels: models,
          llmDownloaded: Boolean(remaining),
          llmCustomImported: targetId === 'custom' ? false : state.settings.llmCustomImported,
          llmStatus: `Removed ${llmLabelForId(targetId)}.`,
        },
      };
      voiceState = { ...voiceState, llmReady: Boolean(remaining), activeLlmLabel };
      pushState();
      pushVoice();
    },
    downloadLocalLlm() {
      record('downloadLocalLlm');
      const targetId = state.settings?.selectedLlmModelId || 'qwen3-0.6b';
      const models = (state.settings?.llmModels || DEFAULT_LLM_MODELS).map(m => ({
        ...m,
        downloaded: m.id === targetId ? true : m.downloaded,
        active: m.id === targetId,
      }));
      const activeLlmLabel = llmLabelForId(targetId);
      state = {
        ...state,
        settings: {
          ...state.settings,
          llmModels: models,
          llmDownloaded: true,
          llmEnabled: true,
          llmDownloading: false,
          llmDownloadingModelId: '',
          llmProgress: 100,
          llmStatus: `${activeLlmLabel} ready offline!`,
        },
      };
      voiceState = { ...voiceState, llmReady: true, activeLlmLabel };
      pushState();
      pushVoice();
    },
    importCustomGguf() {
      record('importCustomGguf');
    },
    removeLocalLlm() {
      record('removeLocalLlm');
      const models = (state.settings?.llmModels || DEFAULT_LLM_MODELS).map(m => ({
        ...m,
        downloaded: false,
        active: m.id === 'qwen3-0.6b',
      }));
      state = {
        ...state,
        settings: {
          ...state.settings,
          selectedLlmModelId: 'qwen3-0.6b',
          llmModels: models,
          llmDownloaded: false,
          llmCustomImported: false,
          llmStatus: 'Removed local GGUF model.',
        },
      };
      voiceState = { ...voiceState, llmReady: false, activeLlmLabel: 'Qwen3 0.6B' };
      pushState();
      pushVoice();
    },
    selectNeuralTtsPack(packId) {
      record('selectNeuralTtsPack', packId);
      const packs = (state.settings?.neuralTtsPacks || DEFAULT_NEURAL_TTS_PACKS).map(p => ({
        ...p,
        active: p.id === packId,
      }));
      state = {
        ...state,
        settings: {
          ...state.settings,
          selectedNeuralTtsId: packId || 'auto',
          neuralTtsPacks: packs,
          neuralTtsStatus: `Voice pack set to ${packId || 'auto'}.`,
        },
      };
      pushState();
    },
    downloadNeuralTtsPack(packId) {
      record('downloadNeuralTtsPack', packId);
      const packs = (state.settings?.neuralTtsPacks || DEFAULT_NEURAL_TTS_PACKS).map(p => ({
        ...p,
        downloaded: p.id === packId ? true : p.downloaded,
        active: p.id === packId,
      }));
      state = {
        ...state,
        settings: {
          ...state.settings,
          selectedNeuralTtsId: packId,
          neuralTtsPacks: packs,
          neuralTtsDownloading: false,
          neuralTtsDownloadingId: '',
          neuralTtsProgress: 100,
          neuralTtsStatus: `Neural voice pack ready offline.`,
        },
      };
      pushState();
    },
    cancelNeuralTtsDownload() {
      record('cancelNeuralTtsDownload');
      state = {
        ...state,
        settings: {
          ...state.settings,
          neuralTtsDownloading: false,
          neuralTtsDownloadingId: '',
          neuralTtsProgress: 0,
          neuralTtsStatus: 'Voice pack download cancelled.',
        },
      };
      pushState();
    },
    removeNeuralTtsPack(packId) {
      record('removeNeuralTtsPack', packId);
      const packs = (state.settings?.neuralTtsPacks || DEFAULT_NEURAL_TTS_PACKS).map(p =>
        p.id === packId ? { ...p, downloaded: false, active: false } : p,
      );
      const nextId = state.settings?.selectedNeuralTtsId === packId ? 'auto' : state.settings?.selectedNeuralTtsId || 'auto';
      state = {
        ...state,
        settings: {
          ...state.settings,
          selectedNeuralTtsId: nextId,
          neuralTtsPacks: packs,
          neuralTtsStatus: 'Removed neural voice pack.',
        },
      };
      pushState();
    },
    importLocalVoice() {
      record('importLocalVoice');
    },
    selectEdgeTtsVoice(voiceName) {
      record('selectEdgeTtsVoice', voiceName);
      const clean = String(voiceName || '').trim() || 'en-IN-NeerjaNeural';
      state = {
        ...state,
        settings: {
          ...state.settings,
          edgeTtsVoice: clean,
          neuralTtsStatus: `Edge Neural voice set to ${clean}.`,
        },
      };
      pushState();
    },
    fetchEdgeTtsVoices() {
      record('fetchEdgeTtsVoices');
      const voices = state.settings?.edgeTtsVoices || DEFAULT_EDGE_VOICES;
      emit('edgeVoices', voices);
      state = {
        ...state,
        settings: {
          ...state.settings,
          edgeTtsVoices: voices,
          neuralTtsStatus: `Loaded ${voices.length} Edge Neural voices.`,
        },
      };
      pushState();
      pushNotice(`Loaded ${voices.length} Edge Neural voices.`);
    },
    saveCustomTtsConfig(endpoint, apiKey, model, voice, format, clearKey) {
      record('saveCustomTtsConfig', endpoint, apiKey, model, voice, format, Boolean(clearKey));
      const cleanKey = String(apiKey || '').trim();
      const prevHasKey = Boolean(state.settings?.customTtsHasApiKey);
      const nextHasKey = clearKey ? false : cleanKey ? true : prevHasKey;
      const nextHint = clearKey
        ? ''
        : cleanKey
          ? `••••${cleanKey.slice(-4)}`
          : state.settings?.customTtsKeyHint || '';
      const cleanModel = String(model || '').trim() || 'tts-1';
      const cleanFormat = ['mp3', 'wav', 'pcm'].includes(String(format || '').toLowerCase())
        ? String(format).toLowerCase()
        : 'mp3';
      state = {
        ...state,
        settings: {
          ...state.settings,
          customTtsEndpoint: String(endpoint || '').trim(),
          customTtsModel: cleanModel,
          customTtsVoice: String(voice || '').trim() || 'alloy',
          customTtsFormat: cleanFormat,
          customTtsHasApiKey: nextHasKey,
          customTtsKeyHint: nextHint,
          neuralTtsStatus: clearKey
            ? 'Custom TTS API saved (API key cleared).'
            : `Custom TTS API saved (${cleanModel} · ${cleanFormat}).`,
        },
      };
      pushState();
      pushNotice(state.settings.neuralTtsStatus);
    },
    testVoiceSource(sourceId) {
      record('testVoiceSource', sourceId);
      const msg =
        sourceId === 'edge-neural'
          ? 'Microsoft Edge Neural voice is working.'
          : sourceId === 'custom-api'
            ? 'Custom TTS API is working.'
            : `Voice source ${sourceId || 'auto'} tested.`;
      state = {
        ...state,
        settings: { ...state.settings, neuralTtsStatus: msg },
      };
      pushState();
      pushNotice(msg);
    },
    setTtsSpeed(speed) {
      record('setTtsSpeed', Number(speed));
      state = { ...state, settings: { ...state.settings, ttsSpeed: Number(speed) } };
      pushState();
    },
    selectTtsVoice(voiceName) {
      record('selectTtsVoice', voiceName);
      state = { ...state, settings: { ...state.settings, ttsSelectedVoice: voiceName || '' } };
      pushState();
    },
    playTtsSample(voiceName) {
      record('playTtsSample', voiceName || '');
    },
    loadInstalledApps() {
      record('loadInstalledApps');
      emit('apps', apps);
    },
    launchApp(packageName, className) {
      record('launchApp', packageName, className);
    },
  };

  return api;
}

const listeners = new Set();
let backHandler = () => false;
let fallbackMock = null;

function ensureNative() {
  if (typeof window !== 'undefined' && window.TaskAiNative) {
    return window.TaskAiNative;
  }
  if (!fallbackMock) {
    fallbackMock = createMockNativeBridge();
    if (typeof window !== 'undefined') {
      window.TaskAiNative = fallbackMock;
    }
  }
  return fallbackMock;
}

export function resetFallbackMock() {
  fallbackMock = null;
}

export function setupTaskAiReceiver() {
  if (typeof window === 'undefined') return;
  window.__TASKAI__ = {
    receive(eventType, payloadJson) {
      let payload = payloadJson;
      if (typeof payloadJson === 'string') {
        try {
          payload = JSON.parse(payloadJson);
        } catch {
          payload = payloadJson;
        }
      }
      listeners.forEach(fn => fn(eventType, payload));
    },
    handleBack() {
      try {
        return Boolean(backHandler());
      } catch {
        return false;
      }
    },
  };
}

export function subscribeTaskAiEvents(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

export function setBackHandler(fn) {
  backHandler = typeof fn === 'function' ? fn : () => false;
}

export function scrollFocusedFieldIntoView(event) {
  const target = event?.target;
  if (target && typeof target.scrollIntoView === 'function') {
    try {
      target.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    } catch {
      target.scrollIntoView(false);
    }
  }
}

export const nativeBridge = {
  onUiReady: () => ensureNative().onUiReady(),
  setCanGoBack: canGoBack => ensureNative().setCanGoBack(Boolean(canGoBack)),
  exitApp: () => ensureNative().exitApp(),
  setNight: enabled => ensureNative().setNight(Boolean(enabled)),
  setOrbStyle: styleName => ensureNative().setOrbStyle(String(styleName)),
  openExternalUrl: url => ensureNative().openExternalUrl(String(url)),
  onEnterChat: () => ensureNative().onEnterChat(),
  sendMessage: (text, speakReply) => ensureNative().sendMessage(String(text || ''), Boolean(speakReply)),
  pickImages: () => ensureNative().pickImages(),
  removePhoto: uriString => ensureNative().removePhoto(String(uriString)),
  clearChat: () => ensureNative().clearChat(),
  readAloudToggle: entryId => ensureNative().readAloudToggle(Number(entryId)),
  rememberMessage: text => ensureNative().rememberMessage(String(text || '')),
  addQuickEntry: (kind, title, dueMillis = -1, recurrenceRule = '') =>
    ensureNative().addQuickEntry(
      String(kind),
      String(title),
      dueMillis == null ? -1 : Number(dueMillis),
      recurrenceRule == null ? '' : String(recurrenceRule),
    ),
  completeEntry: entryId => ensureNative().completeEntry(Number(entryId)),
  skipEntry: entryId => ensureNative().skipEntry(Number(entryId)),
  snoozeSpoken: entryId => ensureNative().snoozeSpoken(Number(entryId)),
  rescheduleSpoken: (entryId, dueMillis) => ensureNative().rescheduleSpoken(Number(entryId), Number(dueMillis)),
  dismissProactiveAlert: entryId => ensureNative().dismissProactiveAlert(Number(entryId)),
  clearRescheduleRequest: () => ensureNative().clearRescheduleRequest(),
  setSystemAlarm: (hour, minute, label) => ensureNative().setSystemAlarm(Number(hour), Number(minute), String(label || 'Task AI alarm')),
  confirmProposal: () => ensureNative().confirmProposal(),
  dismissProposal: () => ensureNative().dismissProposal(),
  openDatesheet: (kind = 'Exam', initialText = '') => ensureNative().openDatesheet(String(kind), String(initialText || '')),
  updateSheet: (text, kind) => ensureNative().updateSheet(String(text || ''), String(kind || 'Exam')),
  pickDatesheetFile: () => ensureNative().pickDatesheetFile(),
  saveSheet: () => ensureNative().saveSheet(),
  closeSheet: () => ensureNative().closeSheet(),
  lockCaptured: id => ensureNative().lockCaptured(Number(id)),
  dismissCaptured: id => ensureNative().dismissCaptured(Number(id)),
  setStyleLearning: enabled => ensureNative().setStyleLearning(Boolean(enabled)),
  saveCustomPrompt: prompt => ensureNative().saveCustomPrompt(String(prompt || '')),
  resetLocalStyle: () => ensureNative().resetLocalStyle(),
  copyUniversalPrompt: () => ensureNative().copyUniversalPrompt(),
  importPersonalText: raw => ensureNative().importPersonalText(String(raw || '')),
  importChatFile: () => ensureNative().importChatFile(),
  learnAboutMe: response => ensureNative().learnAboutMe(String(response || '')),
  rememberNote: text => ensureNative().rememberNote(String(text || '')),
  forgetMemory: entryId => ensureNative().forgetMemory(Number(entryId)),
  openLiveVoice: () => ensureNative().openLiveVoice(),
  closeLiveVoice: () => ensureNative().closeLiveVoice(),
  liveVoicePrimaryAction: () => ensureNative().liveVoicePrimaryAction(),
  liveVoiceEndSession: () => ensureNative().liveVoiceEndSession(),
  liveVoiceSystemDictate: () => ensureNative().liveVoiceSystemDictate(),
  liveVoiceDownloadWhisper: () => ensureNative().liveVoiceDownloadWhisper(),
  liveVoiceSetInstantMic: enabled => ensureNative().liveVoiceSetInstantMic(Boolean(enabled)),
  liveVoiceSetAutoLoop: enabled => ensureNative().liveVoiceSetAutoLoop(Boolean(enabled)),
  liveVoiceSetBargeIn: enabled => ensureNative().liveVoiceSetBargeIn(Boolean(enabled)),
  testReminderVoice: () => ensureNative().testReminderVoice(),
  requestExactAlarmPermission: () => ensureNative().requestExactAlarmPermission(),
  requestNotificationPermission: () => ensureNative().requestNotificationPermission(),
  requestBatteryOptimizationPermission: () => ensureNative().requestBatteryOptimizationPermission(),
  openNotificationSettings: () => ensureNative().openNotificationSettings(),
  requestOverlayPermission: () => ensureNative().requestOverlayPermission(),
  setIslandEnabled: enabled => ensureNative().setIslandEnabled(Boolean(enabled)),
  setIslandOffset: dp => ensureNative().setIslandOffset(Number(dp)),
  setIslandWidth: dp => ensureNative().setIslandWidth(Number(dp)),
  setIslandSpeakReply: enabled => ensureNative().setIslandSpeakReply(Boolean(enabled)),
  setIslandAutoAlarms: enabled => ensureNative().setIslandAutoAlarms(Boolean(enabled)),
  setIslandLiveLoop: enabled => ensureNative().setIslandLiveLoop(Boolean(enabled)),
  setIslandBargeIn: enabled => ensureNative().setIslandBargeIn(Boolean(enabled)),
  selectWhisperModel: modelId => ensureNative().selectWhisperModel(String(modelId)),
  downloadWhisperModel: () => ensureNative().downloadWhisperModel(),
  tryIslandVoice: () => ensureNative().tryIslandVoice(),
  setLocalLlmEnabled: enabled => ensureNative().setLocalLlmEnabled(Boolean(enabled)),
  selectLocalLlmModel: modelId => ensureNative().selectLocalLlmModel(String(modelId)),
  downloadLocalLlmModel: modelId => ensureNative().downloadLocalLlmModel(String(modelId)),
  cancelLocalLlmDownload: () => ensureNative().cancelLocalLlmDownload(),
  removeLocalLlmModel: modelId => ensureNative().removeLocalLlmModel(String(modelId)),
  downloadLocalLlm: () => ensureNative().downloadLocalLlm(),
  importCustomGguf: () => ensureNative().importCustomGguf(),
  removeLocalLlm: () => ensureNative().removeLocalLlm(),
  selectNeuralTtsPack: packId => ensureNative().selectNeuralTtsPack(String(packId)),
  downloadNeuralTtsPack: packId => ensureNative().downloadNeuralTtsPack(String(packId)),
  cancelNeuralTtsDownload: () => ensureNative().cancelNeuralTtsDownload(),
  removeNeuralTtsPack: packId => ensureNative().removeNeuralTtsPack(String(packId)),
  importLocalVoice: () => ensureNative().importLocalVoice(),
  selectEdgeTtsVoice: voiceName => ensureNative().selectEdgeTtsVoice(String(voiceName || '')),
  fetchEdgeTtsVoices: () => ensureNative().fetchEdgeTtsVoices(),
  saveCustomTtsConfig: (endpoint, apiKey, model, voice, format, clearKey = false) =>
    ensureNative().saveCustomTtsConfig(
      String(endpoint || ''),
      String(apiKey || ''),
      String(model || ''),
      String(voice || ''),
      String(format || ''),
      Boolean(clearKey),
    ),
  testVoiceSource: sourceId => ensureNative().testVoiceSource(String(sourceId || '')),
  setTtsSpeed: speed => ensureNative().setTtsSpeed(Number(speed)),
  selectTtsVoice: voiceName => ensureNative().selectTtsVoice(String(voiceName || '')),
  playTtsSample: voiceName => ensureNative().playTtsSample(String(voiceName || '')),
  loadInstalledApps: () => ensureNative().loadInstalledApps(),
  launchApp: (packageName, className) => ensureNative().launchApp(String(packageName), String(className)),
};
