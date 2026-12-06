import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  createInitialInsets,
  createInitialVoiceState,
  createInitialWebState,
  nativeBridge,
  scrollFocusedFieldIntoView,
  setBackHandler,
  subscribeTaskAiEvents,
} from './bridge/nativeBridge.js';
import AuroraCanvas from './components/AuroraCanvas.jsx';
import { ArcGlassContainer, GlassButton, GlassDock, NoticeToast } from './components/GlassPrimitives.jsx';
import {
  CloseIcon,
  ImageIcon,
  MenuIcon,
  MicIcon,
  MoonIcon,
  SendIcon,
  SunIcon,
} from './components/Icons.jsx';
import ThinkingOrb from './components/ThinkingOrb.jsx';
import ChatScreen from './screens/ChatScreen.jsx';
import HomeScreen from './screens/HomeScreen.jsx';
import MemoryScreen from './screens/MemoryScreen.jsx';
import RemindersScreen from './screens/RemindersScreen.jsx';
import SettingsScreen from './screens/SettingsScreen.jsx';
import TasksScreen from './screens/TasksScreen.jsx';
import BriefEditorSheet from './sheets/BriefEditorSheet.jsx';
import CatalogSheet from './sheets/CatalogSheet.jsx';
import LiveVoiceSheet from './sheets/LiveVoiceSheet.jsx';
import MenuSheet from './sheets/MenuSheet.jsx';
import {
  AppPickerModal,
  ClearChatModal,
  MemorySetupModal,
  PickDateTimeModal,
  ProactiveAlertModal,
  ProposalReviewModal,
  QuickEntryModal,
  StylePromptModal,
  UniversalPromptModal,
} from './sheets/Modals.jsx';

export default function App({ initialRoute = 'home' }) {
  const [state, setState] = useState(() => createInitialWebState());
  const [voiceState, setVoiceState] = useState(() => createInitialVoiceState());
  const [apps, setApps] = useState([]);
  const [ttsVoices, setTtsVoices] = useState([]);
  const [insets, setInsets] = useState(() => createInitialInsets());
  const [route, setRoute] = useState(initialRoute);
  const [dialog, setDialog] = useState('');
  const [appQuery, setAppQuery] = useState('');
  const [quickEntryKind, setQuickEntryKind] = useState('');
  const [alarmPickerOpen, setAlarmPickerOpen] = useState(false);
  const [localRescheduleId, setLocalRescheduleId] = useState(null);
  const [permissionCardDismissed, setPermissionCardDismissed] = useState(false);
  const [notice, setNotice] = useState(null);
  const [draft, setDraft] = useState('');
  const [voiceDraft, setVoiceDraft] = useState(false);
  const [introDone, setIntroDone] = useState(false);
  const noticeTimerRef = useRef(null);

  const systemReducedMotion = useMemo(() => {
    if (typeof window === 'undefined' || !window.matchMedia) return false;
    return window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  }, []);
  const reducedMotion = systemReducedMotion || insets.animatorsEnabled === false;

  useEffect(() => {
    if (reducedMotion) {
      setIntroDone(true);
      return undefined;
    }
    const timer = setTimeout(() => setIntroDone(true), 2050);
    return () => clearTimeout(timer);
  }, [reducedMotion]);

  // Apply theme, reduced-motion, and safe-area inset CSS variables
  useEffect(() => {
    if (typeof document === 'undefined') return;
    const root = document.documentElement;
    root.dataset.theme = state.night ? 'dark' : 'light';
    root.dataset.reducedMotion = reducedMotion ? 'true' : 'false';
    root.style.setProperty('--inset-top', `${Number(insets.top || 0)}px`);
    root.style.setProperty('--inset-bottom', `${Number(insets.bottom || 0)}px`);
    root.style.setProperty('--inset-left', `${Number(insets.left || 0)}px`);
    root.style.setProperty('--inset-right', `${Number(insets.right || 0)}px`);
    root.style.setProperty('--ime-bottom', `${Number(insets.imeBottom || 0)}px`);
  }, [state.night, reducedMotion, insets]);

  // Reset session permission card dismiss when any required permission flips back to missing
  useEffect(() => {
    const s = state.settings || {};
    if (
      state.exactAlarmNeeded ||
      s.notificationsEnabled === false ||
      s.canScheduleExact === false ||
      s.batteryOptimizationUnrestricted === false
    ) {
      setPermissionCardDismissed(false);
    }
  }, [
    state.exactAlarmNeeded,
    state.settings?.notificationsEnabled,
    state.settings?.canScheduleExact,
    state.settings?.batteryOptimizationUnrestricted,
  ]);

  // Subscribe to window.__TASKAI__.receive events
  useEffect(() => {
    const unsubscribe = subscribeTaskAiEvents((eventType, payload) => {
      if (!payload && eventType !== 'notice') return;
      switch (eventType) {
        case 'state':
          setState(prev => ({ ...prev, ...payload }));
          break;
        case 'voiceState':
          setVoiceState(prev => ({ ...prev, ...payload }));
          break;
        case 'apps':
          setApps(Array.isArray(payload) ? payload : []);
          break;
        case 'ttsVoices':
          setTtsVoices(Array.isArray(payload) ? payload : []);
          break;
        case 'edgeVoices':
          setState(prev => ({
            ...prev,
            settings: {
              ...(prev.settings || {}),
              edgeTtsVoices: Array.isArray(payload) ? payload : [],
            },
          }));
          break;
        case 'insets':
          setInsets(prev => ({ ...prev, ...payload }));
          break;
        case 'navigate': {
          if (payload.openDialog === 'voice-studio') {
            setRoute('voice-studio');
          } else {
            if (payload.route) setRoute(payload.route);
            if (payload.openDialog) {
              setDialog(payload.openDialog);
              if (payload.openDialog === 'app-picker') {
                setAppQuery(payload.query || '');
                nativeBridge.loadInstalledApps();
              }
            }
          }
          if (typeof payload.draft === 'string') {
            setDraft(prev => {
              const incoming = payload.draft;
              if (payload.appendDraft && prev.trim()) {
                return `${prev.trim()} ${incoming}`.slice(0, 1600);
              }
              return incoming.slice(0, 1600);
            });
            if (payload.voiceDraft) setVoiceDraft(true);
          }
          break;
        }
        case 'notice': {
          const msg = typeof payload === 'string' ? payload : payload?.message;
          if (msg) {
            setNotice({ message: msg, id: payload?.id ?? Date.now() });
            if (noticeTimerRef.current) clearTimeout(noticeTimerRef.current);
            noticeTimerRef.current = setTimeout(() => setNotice(null), 4000);
          }
          break;
        }
        default:
          break;
      }
    });

    nativeBridge.onUiReady();
    return () => {
      unsubscribe();
      if (noticeTimerRef.current) clearTimeout(noticeTimerRef.current);
    };
  }, []);

  const effectiveRescheduleId =
    localRescheduleId ?? (state.rescheduleTargetId != null ? state.rescheduleTargetId : null);

  const hasOpenOverlay = Boolean(
    voiceState.open ||
      state.activeProactiveAlert ||
      state.sheet ||
      state.proposal ||
      effectiveRescheduleId != null ||
      alarmPickerOpen ||
      quickEntryKind ||
      dialog,
  );

  // Sync predictive back state & register JS handleBack()
  useEffect(() => {
    const canGoBack = route !== 'home' || hasOpenOverlay;
    nativeBridge.setCanGoBack(canGoBack);

    setBackHandler(() => {
      if (state.activeProactiveAlert) {
        nativeBridge.dismissProactiveAlert(state.activeProactiveAlert.id);
        return true;
      }
      if (effectiveRescheduleId != null) {
        setLocalRescheduleId(null);
        nativeBridge.clearRescheduleRequest();
        return true;
      }
      if (alarmPickerOpen) {
        setAlarmPickerOpen(false);
        return true;
      }
      if (quickEntryKind) {
        setQuickEntryKind('');
        return true;
      }
      if (state.proposal) {
        nativeBridge.dismissProposal();
        return true;
      }
      if (state.sheet) {
        nativeBridge.closeSheet();
        return true;
      }
      if (voiceState.open) {
        nativeBridge.closeLiveVoice();
        return true;
      }
      if (dialog) {
        setDialog('');
        return true;
      }
      if (route === 'voice-studio') {
        setRoute('settings');
        return true;
      }
      if (route !== 'home') {
        setRoute('home');
        return true;
      }
      return false;
    });
  }, [
    route,
    hasOpenOverlay,
    state.activeProactiveAlert,
    state.proposal,
    state.sheet,
    voiceState.open,
    effectiveRescheduleId,
    alarmPickerOpen,
    quickEntryKind,
    dialog,
  ]);

  const handleEnterChat = useCallback(() => {
    nativeBridge.onEnterChat();
  }, []);

  const handleSend = useCallback(() => {
    const clean = draft.trim();
    const photos = Array.isArray(state.selectedPhotos) ? state.selectedPhotos : [];
    if (state.busy || (!clean && photos.length === 0)) return;
    const speakReply = Boolean(voiceDraft && state.settings?.islandSpeakReply);
    nativeBridge.sendMessage(draft, speakReply);
    setRoute('chat');
    setDraft('');
    setVoiceDraft(false);
  }, [draft, voiceDraft, state.busy, state.selectedPhotos, state.settings?.islandSpeakReply]);

  const photos = Array.isArray(state.selectedPhotos) ? state.selectedPhotos : [];
  const showComposer = route === 'home' || route === 'chat';
  const showDock = Number(insets.imeBottom || 0) === 0;

  const voiceStudioHandlers = useMemo(
    () => ({
      onRequestOverlay: nativeBridge.requestOverlayPermission,
      onSetIslandEnabled: nativeBridge.setIslandEnabled,
      onSetIslandOffset: nativeBridge.setIslandOffset,
      onSetIslandWidth: nativeBridge.setIslandWidth,
      onSetIslandSpeakReply: nativeBridge.setIslandSpeakReply,
      onSetIslandAutoAlarms: nativeBridge.setIslandAutoAlarms,
      onSetIslandLiveLoop: nativeBridge.setIslandLiveLoop,
      onSetIslandBargeIn: nativeBridge.setIslandBargeIn,
      onSelectWhisperModel: nativeBridge.selectWhisperModel,
      onDownloadWhisperModel: nativeBridge.downloadWhisperModel,
      onTryIslandVoice: nativeBridge.tryIslandVoice,
      onSetLocalLlmEnabled: nativeBridge.setLocalLlmEnabled,
      onSelectLocalLlmModel: nativeBridge.selectLocalLlmModel,
      onDownloadLocalLlmModel: nativeBridge.downloadLocalLlmModel,
      onCancelLocalLlmDownload: nativeBridge.cancelLocalLlmDownload,
      onRemoveLocalLlmModel: nativeBridge.removeLocalLlmModel,
      onDownloadLocalLlm: nativeBridge.downloadLocalLlm,
      onImportCustomGguf: nativeBridge.importCustomGguf,
      onRemoveLocalLlm: nativeBridge.removeLocalLlm,
      onSelectNeuralTtsPack: nativeBridge.selectNeuralTtsPack,
      onDownloadNeuralTtsPack: nativeBridge.downloadNeuralTtsPack,
      onCancelNeuralTtsDownload: nativeBridge.cancelNeuralTtsDownload,
      onRemoveNeuralTtsPack: nativeBridge.removeNeuralTtsPack,
      onImportLocalVoice: nativeBridge.importLocalVoice,
      onSelectEdgeTtsVoice: nativeBridge.selectEdgeTtsVoice,
      onFetchEdgeTtsVoices: nativeBridge.fetchEdgeTtsVoices,
      onSaveCustomTtsConfig: nativeBridge.saveCustomTtsConfig,
      onTestVoiceSource: nativeBridge.testVoiceSource,
      onSetTtsSpeed: nativeBridge.setTtsSpeed,
      onSelectTtsVoice: nativeBridge.selectTtsVoice,
      onPlayTtsSample: nativeBridge.playTtsSample,
    }),
    [],
  );

  return (
    <div className="aurora-stage-root" data-route={route}>
      <AuroraCanvas
        night={Boolean(state.night)}
        quiet={route !== 'home'}
        still={reducedMotion}
      />

      {/* Cold-launch descending Aurora curtain sweep & Netflix-style Orb -> Task AI opening choreography */}
      {!reducedMotion ? (
        <>
          <div
            aria-hidden="true"
            data-opening-aurora="true"
            className="aurora-opening-curtain pointer-events-none fixed inset-x-0 top-0 z-20 h-[44vh]"
          />
          {!introDone ? (
            <div
              aria-hidden="true"
              data-opening-sequence="true"
              className="opening-stage pointer-events-none fixed inset-0 z-30 flex flex-col items-center justify-center px-6 text-center"
            >
              <div className="opening-orb-hero flex flex-col items-center">
                <ThinkingOrb
                  size={112}
                  style={state.orbStyle || 'Listening'}
                  animated
                  night={Boolean(state.night)}
                  reducedMotion={false}
                />
              </div>

              <div className="opening-wordmark-wrap mt-5 flex flex-col items-center">
                <span className="opening-netflix-wordmark text-[38px] font-extrabold uppercase tracking-[0.06em]">
                  TASK AI
                </span>
                <span className="opening-netflix-ribbon mt-2 h-[2px] w-44 rounded-full" />
              </div>

              <p className="opening-tagline mt-3 text-[11px] font-semibold uppercase tracking-[0.26em] text-[var(--ink-muted)]">
                Private · Voice · On-Device
              </p>
            </div>
          ) : null}
        </>
      ) : null}

      {/* Floating Glass Top Capsule Header matching reference video */}
      <header className="relative z-10 mx-auto flex w-full max-w-[680px] items-center justify-between px-4 py-2">
        <button
          type="button"
          aria-label="Menu"
          onClick={() => setDialog('menu')}
          className="glass-surface pressable inline-flex h-11 w-11 items-center justify-center rounded-full text-[var(--ink)]"
        >
          <MenuIcon size={19} />
        </button>

        <div className="glass-surface flex items-center gap-2 rounded-full px-3.5 py-1.5">
          <ThinkingOrb
            size={24}
            style={state.orbStyle || 'Listening'}
            animated
            night={Boolean(state.night)}
            reducedMotion={reducedMotion}
          />
          <span className="text-[17px] font-bold tracking-tight text-[var(--ink)]">
            Task <span className="text-[var(--rose)]">AI</span>
          </span>
        </div>

        <button
          type="button"
          aria-label={state.night ? 'Switch to light theme' : 'Switch to night theme'}
          onClick={() => nativeBridge.setNight(!state.night)}
          className="glass-surface pressable inline-flex h-11 w-11 items-center justify-center rounded-full text-[var(--ink)]"
        >
          {state.night ? <SunIcon size={19} /> : <MoonIcon size={19} />}
        </button>
      </header>

      {/* Main Scrollable Stage */}
      <main className="scroll-clean relative z-10 flex-1 overflow-y-auto">
        {route === 'home' ? (
          <HomeScreen
            state={state}
            reducedMotion={reducedMotion}
            permissionDismissed={permissionCardDismissed}
            onDismissPermissionCard={() => setPermissionCardDismissed(true)}
            onRequestNotifications={nativeBridge.requestNotificationPermission}
            onRequestExactAlarm={nativeBridge.requestExactAlarmPermission}
            onRequestBatteryOptimization={nativeBridge.requestBatteryOptimizationPermission}
            onNavigate={setRoute}
            onOpenLiveVoice={nativeBridge.openLiveVoice}
            onOpenDatesheet={kind => nativeBridge.openDatesheet(kind, '')}
            onOpenQuickEntry={kind => setQuickEntryKind(kind)}
            onLockCapture={nativeBridge.lockCaptured}
            onDismissCapture={nativeBridge.dismissCaptured}
          />
        ) : null}

        {route === 'tasks' ? (
          <TasksScreen
            state={state}
            onOpenQuickEntry={kind => setQuickEntryKind(kind)}
            onOpenDatesheet={kind => nativeBridge.openDatesheet(kind, '')}
            onCompleteEntry={nativeBridge.completeEntry}
            onSkipEntry={nativeBridge.skipEntry}
            onSnoozeSpoken={nativeBridge.snoozeSpoken}
            onOpenReschedule={id => setLocalRescheduleId(id)}
          />
        ) : null}

        {route === 'chat' ? (
          <ChatScreen
            state={state}
            reducedMotion={reducedMotion}
            onEnterChat={handleEnterChat}
            onStarter={starter => setDraft(starter)}
            onReadAloudToggle={nativeBridge.readAloudToggle}
            onRememberMessage={nativeBridge.rememberMessage}
          />
        ) : null}

        {route === 'reminders' ? (
          <RemindersScreen
            state={state}
            onTestReminderVoice={nativeBridge.testReminderVoice}
            onRequestExactAlarm={nativeBridge.requestExactAlarmPermission}
            onRequestNotifications={nativeBridge.requestNotificationPermission}
            onRequestBatteryOptimization={nativeBridge.requestBatteryOptimizationPermission}
            onCompleteEntry={nativeBridge.completeEntry}
            onSnoozeSpoken={nativeBridge.snoozeSpoken}
            onOpenReschedule={id => setLocalRescheduleId(id)}
            onOpenQuickEntry={kind => setQuickEntryKind(kind)}
            onOpenAlarmPicker={() => setAlarmPickerOpen(true)}
          />
        ) : null}

        {route === 'memory' ? (
          <MemoryScreen
            state={state}
            onSetStyleLearning={nativeBridge.setStyleLearning}
            onOpenStylePrompt={() => setDialog('style-prompt')}
            onImportChatFile={nativeBridge.importChatFile}
            onResetLocalStyle={nativeBridge.resetLocalStyle}
            onCopyUniversalPromptAndOpen={() => {
              nativeBridge.copyUniversalPrompt();
              setDialog('universal-prompt');
            }}
            onImportPersonalText={nativeBridge.importPersonalText}
            onOpenQuickMemory={() => setQuickEntryKind('Memory')}
            onOpenMemorySetup={() => setDialog('memory-setup')}
            onForgetMemory={nativeBridge.forgetMemory}
            onOpenCatalog={() => setDialog('catalog')}
          />
        ) : null}

        {route === 'settings' || route === 'voice-studio' ? (
          <SettingsScreen
            state={state}
            subView={route}
            ttsVoices={ttsVoices}
            reducedMotion={reducedMotion}
            onNavigate={setRoute}
            onSetNight={nativeBridge.setNight}
            onSetOrbStyle={nativeBridge.setOrbStyle}
            onOpenLiveVoice={nativeBridge.openLiveVoice}
            onOpenCatalog={() => setDialog('catalog')}
            onTestReminderVoice={nativeBridge.testReminderVoice}
            onRequestExactAlarm={nativeBridge.requestExactAlarmPermission}
            onRequestNotifications={nativeBridge.requestNotificationPermission}
            onRequestBatteryOptimization={nativeBridge.requestBatteryOptimizationPermission}
            onOpenClearChat={() => setDialog('clear-chat')}
            onOpenNotificationSettings={nativeBridge.openNotificationSettings}
            voiceStudioHandlers={voiceStudioHandlers}
          />
        ) : null}
      </main>

      {/* Bottom Prompt Composer (Home & Chat) */}
      {showComposer ? (
        <div className="relative z-10 mx-auto w-full max-w-[680px] px-3.5 pb-1 pt-1">
          {photos.length > 0 ? (
            <div className="scroll-clean mb-1.5 flex items-center gap-2 overflow-x-auto px-1">
              {photos.map(photo => (
                <div key={photo.uri} className="relative h-12 w-12 shrink-0 overflow-hidden rounded-xl border border-[var(--glass-border)]">
                  <img
                    src={photo.thumbnailDataUrl}
                    alt="Attached preview"
                    className="h-full w-full object-cover"
                  />
                  <button
                    type="button"
                    aria-label="Remove image"
                    onClick={() => nativeBridge.removePhoto(photo.uri)}
                    className="absolute right-0.5 top-0.5 inline-flex h-5 w-5 items-center justify-center rounded-full bg-black/65 text-white"
                  >
                    <CloseIcon size={11} />
                  </button>
                </div>
              ))}
              <span className="shrink-0 text-xs font-medium text-[var(--ink-soft)]">
                {photos.length}/5 images · Offline OCR
              </span>
            </div>
          ) : null}

          <ArcGlassContainer variant="composer" innerClassName="flex items-center gap-2">
            <div className="glass-surface flex min-w-0 flex-1 items-center gap-1 rounded-[28px] px-2 py-1">
              <button
                type="button"
                aria-label="Attach up to five images"
                disabled={Boolean(state.busy) || photos.length >= 5}
                onClick={nativeBridge.pickImages}
                className="pressable inline-flex h-11 w-10 shrink-0 items-center justify-center rounded-full text-[var(--ink-soft)] disabled:opacity-40"
              >
                <ImageIcon size={19} />
              </button>

              <textarea
                aria-label="Message Task AI"
                rows={1}
                value={draft}
                onFocus={scrollFocusedFieldIntoView}
                onChange={e => {
                  const next = e.target.value.slice(0, 1600);
                  setDraft(next);
                  if (!next.trim()) setVoiceDraft(false);
                }}
                onKeyDown={e => {
                  if (e.key === 'Enter' && !e.shiftKey) {
                    e.preventDefault();
                    handleSend();
                  }
                }}
                placeholder="Message Task AI..."
                className="max-h-28 min-w-0 flex-1 resize-none bg-transparent py-2.5 pr-2 text-sm text-[var(--ink)] placeholder:text-[var(--ink-muted)] focus:outline-none"
              />
            </div>

            <div className="glass-surface flex shrink-0 items-center gap-0.5 rounded-[28px] p-1">
              <button
                type="button"
                aria-label="Live voice conversation"
                disabled={Boolean(state.busy)}
                onClick={nativeBridge.openLiveVoice}
                className="pressable inline-flex h-11 w-11 shrink-0 items-center justify-center rounded-full text-[var(--ink-soft)] disabled:opacity-40"
              >
                <MicIcon size={19} />
              </button>

              <button
                type="button"
                aria-label="Send message"
                disabled={Boolean(state.busy) || (!draft.trim() && photos.length === 0)}
                onClick={handleSend}
                className="pressable inline-flex h-11 w-11 shrink-0 items-center justify-center rounded-full bg-[var(--accent)] text-[var(--accent-ink)] shadow-sm disabled:bg-transparent disabled:text-[var(--ink-muted)] disabled:shadow-none disabled:opacity-40"
              >
                <SendIcon size={18} />
              </button>
            </div>
          </ArcGlassContainer>
        </div>
      ) : null}

      {/* Floating Bottom Glass Dock (hidden when IME keyboard is visible) */}
      {showDock ? (
        <div className="relative z-10">
          <GlassDock route={route} onSelect={setRoute} />
        </div>
      ) : null}

      {/* Top Floating Notice Toast */}
      <NoticeToast notice={notice} onDismiss={() => setNotice(null)} />

      {/* Sheets & Modals */}
      <MenuSheet
        open={dialog === 'menu'}
        night={Boolean(state.night)}
        orbStyle={state.orbStyle}
        reducedMotion={reducedMotion}
        onClose={() => setDialog('')}
        onNavigate={setRoute}
        onOpenCatalog={() => setDialog('catalog')}
        onOpenDatesheet={kind => nativeBridge.openDatesheet(kind, '')}
        onExploreHackathons={() => nativeBridge.openExternalUrl('https://devfolio.co/hackathons')}
      />

      <CatalogSheet
        open={dialog === 'catalog'}
        catalog={state.capabilityCatalog}
        onClose={() => setDialog('')}
        onPickExample={example => {
          setDraft(example);
          setDialog('');
          setRoute('chat');
        }}
      />

      <LiveVoiceSheet
        voiceState={voiceState}
        night={Boolean(state.night)}
        reducedMotion={reducedMotion}
        onClose={nativeBridge.closeLiveVoice}
        onOpenVoiceStudio={() => {
          nativeBridge.closeLiveVoice();
          setRoute('voice-studio');
        }}
        onPrimaryAction={nativeBridge.liveVoicePrimaryAction}
        onEndSession={nativeBridge.liveVoiceEndSession}
        onSystemDictate={nativeBridge.liveVoiceSystemDictate}
        onDownloadWhisper={nativeBridge.liveVoiceDownloadWhisper}
        onSetInstantMic={nativeBridge.liveVoiceSetInstantMic}
        onSetAutoLoop={nativeBridge.liveVoiceSetAutoLoop}
        onSetBargeIn={nativeBridge.liveVoiceSetBargeIn}
      />

      <BriefEditorSheet
        sheet={state.sheet}
        busy={Boolean(state.busy)}
        onUpdateSheet={nativeBridge.updateSheet}
        onPickFile={nativeBridge.pickDatesheetFile}
        onSave={nativeBridge.saveSheet}
        onClose={nativeBridge.closeSheet}
      />

      <ProactiveAlertModal
        alert={effectiveRescheduleId != null ? null : state.activeProactiveAlert}
        night={Boolean(state.night)}
        reducedMotion={reducedMotion}
        onComplete={nativeBridge.completeEntry}
        onSnooze={nativeBridge.snoozeSpoken}
        onPickTime={id => {
          nativeBridge.dismissProactiveAlert(id);
          setLocalRescheduleId(id);
        }}
        onDismiss={nativeBridge.dismissProactiveAlert}
      />

      <PickDateTimeModal
        open={effectiveRescheduleId != null || alarmPickerOpen}
        mode={alarmPickerOpen ? 'alarm' : 'reschedule'}
        targetId={effectiveRescheduleId}
        onReschedule={nativeBridge.rescheduleSpoken}
        onComplete={nativeBridge.completeEntry}
        onSnooze={nativeBridge.snoozeSpoken}
        onSetAlarm={nativeBridge.setSystemAlarm}
        onClose={() => {
          setAlarmPickerOpen(false);
          setLocalRescheduleId(null);
          nativeBridge.clearRescheduleRequest();
          if (state.activeProactiveAlert?.id != null) {
            nativeBridge.dismissProactiveAlert(state.activeProactiveAlert.id);
          }
        }}
      />

      <ProposalReviewModal
        proposal={state.proposal}
        settings={state.settings}
        busy={Boolean(state.busy)}
        onConfirm={nativeBridge.confirmProposal}
        onDismiss={nativeBridge.dismissProposal}
        onRequestExactAlarm={nativeBridge.requestExactAlarmPermission}
        onRequestNotifications={nativeBridge.requestNotificationPermission}
      />

      <MemorySetupModal
        open={dialog === 'memory-setup'}
        busy={Boolean(state.busy)}
        onSave={nativeBridge.learnAboutMe}
        onClose={() => setDialog('')}
      />

      <UniversalPromptModal
        open={dialog === 'universal-prompt'}
        promptText={state.universalMemoryPrompt}
        busy={Boolean(state.busy)}
        onCopyAgain={nativeBridge.copyUniversalPrompt}
        onImport={nativeBridge.importPersonalText}
        onClose={() => setDialog('')}
      />

      <StylePromptModal
        open={dialog === 'style-prompt'}
        initialPrompt={state.localStyle?.customPrompt || ''}
        busy={Boolean(state.busy)}
        onSave={nativeBridge.saveCustomPrompt}
        onClose={() => setDialog('')}
      />

      <QuickEntryModal
        kind={quickEntryKind}
        onSave={nativeBridge.addQuickEntry}
        onClose={() => setQuickEntryKind('')}
      />

      <AppPickerModal
        open={dialog === 'app-picker'}
        initialQuery={appQuery}
        apps={apps}
        onLaunchApp={nativeBridge.launchApp}
        onClose={() => setDialog('')}
      />

      <ClearChatModal
        open={dialog === 'clear-chat'}
        onConfirm={nativeBridge.clearChat}
        onClose={() => setDialog('')}
      />
    </div>
  );
}
