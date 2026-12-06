import React from 'react';
import { GlassButton, GlassCard, GlassSwitch } from '../components/GlassPrimitives.jsx';
import { CloseIcon } from '../components/Icons.jsx';
import ThinkingOrb from '../components/ThinkingOrb.jsx';

export default function LiveVoiceSheet({
  voiceState,
  night,
  reducedMotion,
  onClose,
  onOpenVoiceStudio,
  onPrimaryAction,
  onEndSession,
  onSystemDictate,
  onDownloadWhisper,
  onSetInstantMic,
  onSetAutoLoop,
  onSetBargeIn,
}) {
  if (!voiceState?.open) return null;

  const phase = voiceState.phase || 'IDLE';
  const rawLevel = Number(voiceState.audioLevel || 0);
  const audioLevel = Number.isFinite(rawLevel) ? Math.min(1, Math.max(0.06, rawLevel)) : 0.06;
  const hasVoiceEngine =
    (Boolean(voiceState.instantMic) && Boolean(voiceState.systemMicAvailable)) ||
    Boolean(voiceState.whisperReady);
  const canStartVoice = Boolean(voiceState.hasMicPermission) && hasVoiceEngine;
  const primaryDisabled = Boolean(voiceState.hasMicPermission) && !hasVoiceEngine && phase === 'IDLE';

  const sttBadge =
    voiceState.instantMic && voiceState.systemMicAvailable
      ? 'STT: Instant Mic'
      : voiceState.whisperReady
        ? `STT: ${voiceState.selectedWhisperId || 'hinglish-swift-q5_1'}`
        : voiceState.systemMicAvailable
          ? 'STT: System Mic'
          : 'STT: Setup Whisper';

  const primaryLabel =
    phase === 'LISTENING'
      ? 'Finish Turn'
      : phase === 'SPEAKING'
        ? 'Interrupt'
        : phase === 'IDLE'
          ? voiceState.hasMicPermission
            ? 'Start Talking'
            : 'Allow Mic & Start'
          : 'Stop';

  return (
    <div
      className="fixed inset-0 z-40 flex items-end justify-center bg-black/40 backdrop-blur-xs"
      role="dialog"
      aria-modal="true"
      aria-label="Live Local Voice"
      onClick={onClose}
    >
      <div
        className="glass-sheet sheet-enter modal-scroll-safe max-h-[92vh] w-full max-w-[640px] overflow-y-auto rounded-t-[30px] px-5 pb-6 pt-4 space-y-3"
        onClick={e => e.stopPropagation()}
      >
        {/* Header */}
        <div className="flex items-center justify-between gap-2">
          <h2 className="text-xl font-bold text-[var(--ink)]">Live Local Voice</h2>
          <div className="flex items-center gap-1">
            <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={onOpenVoiceStudio}>
              Voice Studio
            </GlassButton>
            <button
              type="button"
              onClick={onClose}
              aria-label="Close live voice"
              className="pressable inline-flex h-11 w-11 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--accent-soft)]"
            >
              <CloseIcon size={18} />
            </button>
          </div>
        </div>

        {/* Engine Badges */}
        <div className="flex flex-wrap gap-1.5">
          <button
            type="button"
            onClick={() => {
              if (voiceState.systemMicAvailable && voiceState.whisperReady) {
                onSetInstantMic(!voiceState.instantMic);
              }
            }}
            className="rounded-full border border-[var(--glass-border)] bg-[var(--accent-soft)] px-2.5 py-1 text-[11px] font-semibold text-[var(--accent)]"
          >
            {sttBadge}
          </button>
          <span className="rounded-full border border-[var(--glass-border)] bg-[var(--input-bg)] px-2.5 py-1 text-[11px] font-medium text-[var(--ink-soft)]">
            Silero VAD
          </span>
          <span
            data-testid="live-voice-tts-badge"
            className="rounded-full border border-[var(--glass-border)] bg-[var(--input-bg)] px-2.5 py-1 text-[11px] font-medium text-[var(--ink-soft)]"
          >
            TTS: {voiceState.activeTtsLabel || 'System TTS'}
          </span>
          {voiceState.llmReady ? (
            <span className="rounded-full border border-[var(--rose)]/40 bg-[var(--rose-soft)] px-2.5 py-1 text-[11px] font-semibold text-[var(--rose)]">
              {voiceState.activeLlmLabel || 'Qwen3 0.6B'}
            </span>
          ) : null}
        </div>

        {/* Orb & Audio Level Visualizer */}
        <div className="flex flex-col items-center justify-center py-2">
          <ThinkingOrb
            size={84}
            style={phase === 'SPEAKING' ? 'Composing' : 'Listening'}
            animated={phase !== 'IDLE'}
            night={night}
            reducedMotion={reducedMotion}
          />
          <p className="mt-2 text-center text-sm font-medium text-[var(--ink-soft)]">
            {voiceState.partialText ? `Heard: ${voiceState.partialText}` : voiceState.statusText}
          </p>
          {phase === 'LISTENING' || phase === 'SPEAKING' ? (
            <div className="mt-2 h-1.5 w-3/5 overflow-hidden rounded-full bg-[var(--divider)]">
              <div
                className="h-full rounded-full bg-[var(--accent)] transition-all duration-100"
                style={{ width: `${Math.round(audioLevel * 100)}%` }}
              />
            </div>
          ) : null}
        </div>

        {/* Transcript Card */}
        {voiceState.lastUserText || voiceState.lastReplyText ? (
          <GlassCard className="space-y-1.5">
            {voiceState.lastUserText ? (
              <p className="text-xs font-medium text-[var(--accent)]">You: {voiceState.lastUserText}</p>
            ) : null}
            {voiceState.lastReplyText ? (
              <p className="text-sm text-[var(--ink)]">Task AI: {String(voiceState.lastReplyText).slice(0, 240)}</p>
            ) : null}
          </GlassCard>
        ) : null}

        {/* Whisper Download Card when missing */}
        {!voiceState.whisperReady ? (
          <GlassCard className="space-y-2.5">
            <p className="text-xs text-[var(--ink-soft)]">
              {voiceState.systemMicAvailable
                ? 'Download Hinglish Whisper (57 MB) for offline hands-free voice chat, or use Android System Mic now.'
                : 'Download Hinglish Whisper (57 MB) for 100% offline hands-free voice chat on this device.'}
            </p>
            {voiceState.downloadingWhisper ? (
              <div className="h-2 w-full overflow-hidden rounded-full bg-[var(--divider)]">
                <div
                  className="h-full bg-[var(--accent)] transition-all"
                  style={{ width: `${Math.min(100, Math.max(0, voiceState.whisperProgress || 0))}%` }}
                />
              </div>
            ) : null}
            <div className="flex flex-wrap gap-2">
              <GlassButton
                variant="primary"
                className="min-h-10 px-3.5 text-xs"
                disabled={Boolean(voiceState.downloadingWhisper)}
                onClick={onDownloadWhisper}
              >
                {voiceState.downloadingWhisper ? `${voiceState.whisperProgress || 0}%` : 'Get Hinglish Mic (57 MB)'}
              </GlassButton>
              {voiceState.systemMicAvailable ? (
                <GlassButton variant="secondary" className="min-h-10 px-3.5 text-xs" onClick={onSystemDictate}>
                  System Mic
                </GlassButton>
              ) : null}
            </div>
          </GlassCard>
        ) : null}

        {/* Primary & End Session Controls */}
        <div className="flex items-center gap-2.5">
          <GlassButton
            variant="primary"
            className="flex-1"
            disabled={primaryDisabled}
            onClick={onPrimaryAction}
          >
            {primaryLabel}
          </GlassButton>
          {phase !== 'IDLE' ? (
            <GlassButton variant="secondary" onClick={onEndSession}>
              End Session
            </GlassButton>
          ) : null}
        </div>

        {/* Toggles */}
        <div className="space-y-1 pt-1">
          {voiceState.systemMicAvailable && voiceState.whisperReady ? (
            <GlassSwitch
              label="Instant Mic (fast reply vs Whisper)"
              checked={Boolean(voiceState.instantMic)}
              onChange={onSetInstantMic}
            />
          ) : null}
          <GlassSwitch
            label="Continuous conversation loop"
            checked={Boolean(voiceState.autoLoop)}
            onChange={onSetAutoLoop}
          />
          <GlassSwitch
            label="Hands-free interrupt (use earphones)"
            checked={Boolean(voiceState.bargeIn)}
            onChange={onSetBargeIn}
          />
        </div>
      </div>
    </div>
  );
}
