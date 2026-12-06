import React, { useEffect, useState } from 'react';
import {
  ALL_ORB_STYLES,
  DEFAULT_EDGE_VOICES,
  DEFAULT_LLM_MODELS,
  DEFAULT_NEURAL_TTS_PACKS,
} from '../bridge/nativeBridge.js';
import {
  GlassButton,
  GlassCard,
  GlassPill,
  GlassSlider,
  GlassSwitch,
  ProactivePermissionCard,
  SectionHeader,
} from '../components/GlassPrimitives.jsx';
import { MicIcon, MoonIcon, SunIcon, VolumeIcon } from '../components/Icons.jsx';
import ThinkingOrb from '../components/ThinkingOrb.jsx';
import { SilentModeComingSoonRow } from './RemindersScreen.jsx';

function VoiceStudioSection({
  state,
  ttsVoices,
  onRequestOverlay,
  onSetIslandEnabled,
  onSetIslandOffset,
  onSetIslandWidth,
  onSetIslandSpeakReply,
  onSetIslandAutoAlarms,
  onSetIslandLiveLoop,
  onSetIslandBargeIn,
  onSelectWhisperModel,
  onDownloadWhisperModel,
  onTryIslandVoice,
  onSetLocalLlmEnabled,
  onSelectLocalLlmModel,
  onDownloadLocalLlmModel,
  onCancelLocalLlmDownload,
  onRemoveLocalLlmModel,
  onImportCustomGguf,
  onSelectNeuralTtsPack,
  onDownloadNeuralTtsPack,
  onCancelNeuralTtsDownload,
  onRemoveNeuralTtsPack,
  onImportLocalVoice,
  onSelectEdgeTtsVoice,
  onFetchEdgeTtsVoices,
  onSaveCustomTtsConfig,
  onTestVoiceSource,
  onSetTtsSpeed,
  onSelectTtsVoice,
  onPlayTtsSample,
  onRequestExactAlarm,
  onOpenNotificationSettings,
}) {
  const s = state.settings || {};
  const whisperModels = Array.isArray(s.whisperModels) ? s.whisperModels : [];
  const llmModels = Array.isArray(s.llmModels) && s.llmModels.length > 0 ? s.llmModels : DEFAULT_LLM_MODELS;
  const neuralPacks =
    Array.isArray(s.neuralTtsPacks) && s.neuralTtsPacks.length > 0
      ? s.neuralTtsPacks
      : DEFAULT_NEURAL_TTS_PACKS;
  const edgeVoices =
    Array.isArray(s.edgeTtsVoices) && s.edgeTtsVoices.length > 0
      ? s.edgeTtsVoices
      : DEFAULT_EDGE_VOICES;
  const selectedLlmId = s.selectedLlmModelId || 'qwen3-0.6b';
  const selectedTtsId = s.selectedNeuralTtsId || 'auto';
  const selectedEdgeVoice = s.edgeTtsVoice || 'en-IN-NeerjaNeural';
  const anyLlmDownloaded = Boolean(s.llmDownloaded || llmModels.some(m => m.downloaded));
  const voices = Array.isArray(ttsVoices) ? ttsVoices : [];
  const islandOffset = Number(s.islandOffset ?? 0);
  const islandWidth = Number(s.islandWidth ?? 112);
  const ttsSpeed = Number(s.ttsSpeed ?? 1.06);

  const [customEndpoint, setCustomEndpoint] = useState(s.customTtsEndpoint || '');
  const [customApiKey, setCustomApiKey] = useState('');
  const [customModel, setCustomModel] = useState(s.customTtsModel || 'tts-1');
  const [customVoice, setCustomVoice] = useState(s.customTtsVoice || 'alloy');
  const [customFormat, setCustomFormat] = useState(s.customTtsFormat || 'mp3');

  useEffect(() => {
    setCustomEndpoint(s.customTtsEndpoint || '');
  }, [s.customTtsEndpoint]);

  useEffect(() => {
    setCustomModel(s.customTtsModel || 'tts-1');
  }, [s.customTtsModel]);

  useEffect(() => {
    setCustomVoice(s.customTtsVoice || 'alloy');
  }, [s.customTtsVoice]);

  useEffect(() => {
    setCustomFormat(s.customTtsFormat || 'mp3');
  }, [s.customTtsFormat]);

  useEffect(() => {
    if (s.customTtsHasApiKey || s.customTtsKeyHint === '') {
      setCustomApiKey('');
    }
  }, [s.customTtsHasApiKey, s.customTtsKeyHint]);

  return (
    <div className="space-y-3.5" data-section="voice-studio">
      {/* Floating Island Overlay Card */}
      <GlassCard className="space-y-3">
        <div className="flex items-center gap-2">
          <MicIcon size={18} className="text-[var(--accent)]" />
          <h3 className="text-base font-semibold text-[var(--ink)]">Tap the pill to talk</h3>
        </div>
        <p className="text-xs leading-relaxed text-[var(--ink-soft)]">
          Island stays available over supported apps while your phone is unlocked. 100% offline — the microphone starts only after a tap.
        </p>

        {!s.overlayGranted ? (
          <GlassButton variant="primary" onClick={onRequestOverlay}>
            Allow overlay
          </GlassButton>
        ) : (
          <GlassSwitch
            label="Floating Island"
            checked={Boolean(s.islandActive)}
            onChange={onSetIslandEnabled}
          />
        )}

        {s.islandStatus ? (
          <div className="rounded-xl bg-[var(--accent-soft)] px-3 py-2 text-xs text-[var(--accent)]">
            {s.islandStatus}
          </div>
        ) : null}
      </GlassCard>

      {/* Island Height */}
      <GlassCard className="space-y-2.5">
        <GlassSlider
          label="Island height"
          min={0}
          max={48}
          step={1}
          value={islandOffset}
          valueLabel={islandOffset === 0 ? 'Closest to the camera (default)' : `${islandOffset} dp below default`}
          onChange={onSetIslandOffset}
        />
        <div className="flex flex-wrap gap-2">
          <GlassButton
            variant="ghost"
            className="min-h-10 px-3 text-xs"
            disabled={islandOffset <= 0}
            onClick={() => onSetIslandOffset(Math.max(0, islandOffset - 4))}
          >
            Up
          </GlassButton>
          <GlassButton
            variant="ghost"
            className="min-h-10 px-3 text-xs"
            disabled={islandOffset >= 48}
            onClick={() => onSetIslandOffset(Math.min(48, islandOffset + 4))}
          >
            Down
          </GlassButton>
          <GlassButton
            variant="ghost"
            className="min-h-10 px-3 text-xs"
            disabled={islandOffset === 0}
            onClick={() => onSetIslandOffset(0)}
          >
            Reset
          </GlassButton>
        </div>
      </GlassCard>

      {/* Island Width */}
      <GlassCard>
        <GlassSlider
          label="Island width"
          min={88}
          max={152}
          step={1}
          value={islandWidth}
          valueLabel={`${islandWidth} dp`}
          onChange={onSetIslandWidth}
        />
      </GlassCard>

      {/* Offline Voice & Replies */}
      <GlassCard className="space-y-2">
        <h3 className="text-base font-semibold text-[var(--ink)]">Offline Voice & Replies</h3>
        <GlassSwitch
          label="Speak replies from Island"
          subtitle="Uses your phone's local Hindi/English speech engine with zero cloud calls."
          checked={Boolean(s.islandSpeakReply)}
          onChange={onSetIslandSpeakReply}
        />
        <div className="h-px bg-[var(--divider)]" />
        <SilentModeComingSoonRow />
      </GlassCard>

      {/* Whisper Recognition Model */}
      <GlassCard className="space-y-3">
        <h3 className="text-base font-semibold text-[var(--ink)]">Whisper recognition model</h3>
        <select
          aria-label="Whisper recognition model"
          value={s.selectedWhisperId || 'hinglish-swift-q5_1'}
          disabled={Boolean(s.whisperDownloading)}
          onChange={e => onSelectWhisperModel(e.target.value)}
          className="glass-input min-h-12 w-full rounded-2xl px-3.5 py-2 text-sm"
        >
          {whisperModels.map(m => (
            <option key={m.id} value={m.id}>
              {m.id} · {m.sizeLabel} · {m.englishOnly ? 'English' : 'Multilingual'}
            </option>
          ))}
        </select>

        <p className="text-xs text-[var(--ink-soft)]">
          {s.whisperReady
            ? 'Model ready for offline transcription.'
            : 'Download this model once. Try hinglish-swift-q5_1 or base for Hinglish.'}
        </p>
        <p className="text-xs text-[var(--ink-muted)]">
          Large models can be slow or run out of memory on phones.
        </p>

        {s.whisperDownloading ? (
          <div className="h-2 w-full overflow-hidden rounded-full bg-[var(--divider)]">
            <div
              className="h-full bg-[var(--accent)] transition-all"
              style={{ width: `${Math.min(100, Math.max(0, s.whisperProgress || 0))}%` }}
            />
          </div>
        ) : null}

        <GlassButton
          variant="primary"
          disabled={Boolean(s.whisperDownloading)}
          onClick={s.whisperReady ? onTryIslandVoice : onDownloadWhisperModel}
        >
          {s.whisperReady
            ? 'Try voice'
            : s.whisperDownloading
              ? `Downloading ${s.whisperProgress || 0}%…`
              : 'Download model'}
        </GlassButton>
      </GlassCard>

      {/* Auto-set clear voice alarms */}
      <GlassCard className="space-y-2">
        <GlassSwitch
          label="Auto-set clear voice alarms"
          subtitle="Example: Set an alarm for tomorrow morning 5 AM. Task AI uses its own audible alarm notification and confirms the date and time."
          checked={Boolean(s.islandAutoAlarms)}
          onChange={onSetIslandAutoAlarms}
        />
        <div className="flex flex-wrap gap-2">
          {!s.canScheduleExact ? (
            <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={onRequestExactAlarm}>
              Allow exact alarms
            </GlassButton>
          ) : null}
          <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={onOpenNotificationSettings}>
            Alarm notification settings
          </GlassButton>
        </div>
      </GlassCard>

      {/* Hybrid Live Mode (Silero VAD) */}
      <GlassCard className="space-y-2">
        <h3 className="text-base font-semibold text-[var(--ink)]">Hybrid Live Mode</h3>
        <GlassSwitch
          label="Continuous Island voice loop"
          checked={Boolean(s.islandLiveLoop)}
          onChange={onSetIslandLiveLoop}
        />
        <GlassSwitch
          label="Interrupt mid-speech (Silero VAD)"
          subtitle="Silero VAD is bundled inside the APK for auto turn detection and speech barge-in."
          checked={Boolean(s.islandBargeIn)}
          onChange={onSetIslandBargeIn}
        />
      </GlassCard>

      {/* Tier-2 Offline Generative LLMs (llama.cpp: Qwen3, Qwen3.5, Gemma 3 & Custom GGUF) */}
      <GlassCard className="space-y-3" data-section="llm-models">
        <h3 className="text-base font-semibold text-[var(--ink)]">Tier-2 Offline Generative LLM (llama.cpp)</h3>
        <p className="text-xs leading-relaxed text-[var(--ink-soft)]">
          Download and switch between Qwen3 0.6B, Qwen3 1.7B, Qwen3.5 2B, Gemma 3 1B-it, or your custom Hinglish GGUF 100% locally.
        </p>

        <GlassSwitch
          label={
            !s.llmNativeReady
              ? 'Native engine initializing on ARM64'
              : anyLlmDownloaded
                ? `Local LLM active (${llmModels.find(m => m.id === selectedLlmId)?.displayName || selectedLlmId})`
                : 'Enable local generative LLM after downloading a model'
          }
          checked={Boolean(s.llmEnabled && anyLlmDownloaded)}
          disabled={!anyLlmDownloaded}
          onChange={onSetLocalLlmEnabled}
        />

        <div className="divide-y divide-[var(--divider)]">
          {llmModels.map(model => {
            const isActive = model.active || selectedLlmId === model.id;
            const isDownloadingThis = Boolean(s.llmDownloading && s.llmDownloadingModelId === model.id);
            return (
              <div
                key={model.id}
                className="space-y-2 py-3 first:pt-1 last:pb-1"
              >
                <div className="flex items-start justify-between gap-2">
                  <div className="min-w-0 flex-1">
                    <div className="text-sm font-semibold text-[var(--ink)]">{model.displayName}</div>
                    <div className="text-[11px] text-[var(--ink-muted)]">
                      {model.tier} tier · {model.sizeLabel}
                    </div>
                  </div>
                  {isActive && model.downloaded ? (
                    <span className="shrink-0 rounded-full bg-[var(--accent-soft)] px-2.5 py-0.5 text-[11px] font-semibold text-[var(--accent)]">
                      Active
                    </span>
                  ) : null}
                </div>

                {isDownloadingThis ? (
                  <div className="space-y-1.5">
                    <div className="h-2 w-full overflow-hidden rounded-full bg-[var(--divider)]">
                      <div
                        className="h-full bg-[var(--accent)] transition-all"
                        style={{ width: `${Math.min(100, Math.max(0, s.llmProgress || 0))}%` }}
                      />
                    </div>
                    <div className="flex items-center justify-between text-xs text-[var(--ink-soft)]">
                      <span>Downloading {s.llmProgress || 0}%…</span>
                      <GlassButton
                        variant="ghost"
                        className="min-h-8 px-2.5 py-1 text-xs"
                        onClick={onCancelLocalLlmDownload}
                      >
                        Cancel
                      </GlassButton>
                    </div>
                  </div>
                ) : (
                  <div className="flex flex-wrap gap-2">
                    {model.id === 'custom' && !model.downloaded ? (
                      <GlassButton
                        variant="secondary"
                        className="min-h-9 px-3 py-1 text-xs"
                        disabled={Boolean(s.llmDownloading)}
                        onClick={onImportCustomGguf}
                      >
                        Import .gguf
                      </GlassButton>
                    ) : model.downloaded ? (
                      <>
                        {!isActive ? (
                          <GlassButton
                            variant="primary"
                            className="min-h-9 px-3 py-1 text-xs"
                            disabled={Boolean(s.llmDownloading)}
                            onClick={() => onSelectLocalLlmModel(model.id)}
                          >
                            Switch to {model.tier}
                          </GlassButton>
                        ) : null}
                        <GlassButton
                          variant="danger"
                          className="min-h-9 px-3 py-1 text-xs"
                          disabled={Boolean(s.llmDownloading)}
                          onClick={() => onRemoveLocalLlmModel(model.id)}
                        >
                          Remove
                        </GlassButton>
                      </>
                    ) : (
                      <GlassButton
                        variant="primary"
                        className="min-h-9 px-3 py-1 text-xs"
                        disabled={Boolean(s.llmDownloading)}
                        onClick={() => onDownloadLocalLlmModel(model.id)}
                      >
                        Download ({model.sizeLabel})
                      </GlassButton>
                    )}
                  </div>
                )}
              </div>
            );
          })}
        </div>

        {s.llmStatus ? <p className="text-xs text-[var(--accent)]">{s.llmStatus}</p> : null}
      </GlassCard>

      {/* Voice Studio TTS Sources: Offline Neural Packs, Local Import, Edge Neural & Custom TTS API */}
      <GlassCard className="space-y-3" data-section="neural-tts">
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <VolumeIcon size={18} className="text-[var(--accent)]" />
            <h3 className="text-base font-semibold text-[var(--ink)]">
              Voice Studio · TTS Voices & APIs
            </h3>
          </div>
          <span className="shrink-0 rounded-full bg-[var(--accent-soft)] px-2.5 py-0.5 text-[11px] font-semibold text-[var(--accent)]">
            {s.ttsSummary || 'System TTS'}
          </span>
        </div>
        <p className="text-xs text-[var(--ink-soft)]">
          Choose offline neural packs (Supertonic, KittenTTS Nano, Kokoro 82M), import your own voice archive, or connect Microsoft Edge Neural / Custom TTS API.
        </p>

        <div className="flex flex-wrap gap-2">
          <GlassPill
            active={selectedTtsId === 'auto'}
            onClick={() => onSelectNeuralTtsPack('auto')}
          >
            Auto (Neural + System)
          </GlassPill>
          <GlassPill
            active={selectedTtsId === 'system'}
            onClick={() => onSelectNeuralTtsPack('system')}
          >
            System TTS Only (0 MB)
          </GlassPill>
          <GlassPill
            active={selectedTtsId === 'edge-neural'}
            onClick={() => onSelectNeuralTtsPack('edge-neural')}
          >
            Edge Neural TTS (Online)
          </GlassPill>
          <GlassPill
            active={selectedTtsId === 'custom-api'}
            onClick={() => onSelectNeuralTtsPack('custom-api')}
          >
            Custom TTS API
          </GlassPill>
        </div>

        <div className="divide-y divide-[var(--divider)]">
          {neuralPacks.map(pack => {
            const isSelected = selectedTtsId === pack.id;
            const isDownloadingThis = Boolean(s.neuralTtsDownloading && s.neuralTtsDownloadingId === pack.id);
            return (
              <div
                key={pack.id}
                className="space-y-2 py-3 first:pt-1 last:pb-1"
              >
                <div className="flex items-start justify-between gap-2">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="text-sm font-semibold text-[var(--ink)]">{pack.displayName}</span>
                      {pack.imported ? (
                        <span className="rounded-full border border-[var(--glass-border)] bg-[var(--input-bg)] px-2 py-0.5 text-[10px] font-semibold text-[var(--ink-soft)]">
                          Imported
                        </span>
                      ) : null}
                    </div>
                    <div className="text-[11px] text-[var(--ink-muted)]">
                      {String(pack.language || 'en').toUpperCase()} · {pack.sizeLabel}
                    </div>
                  </div>
                  {isSelected ? (
                    <span className="shrink-0 rounded-full bg-[var(--accent-soft)] px-2.5 py-0.5 text-[11px] font-semibold text-[var(--accent)]">
                      Active
                    </span>
                  ) : null}
                </div>

                {isDownloadingThis ? (
                  <div className="space-y-1.5">
                    <div className="h-2 w-full overflow-hidden rounded-full bg-[var(--divider)]">
                      <div
                        className="h-full bg-[var(--accent)] transition-all"
                        style={{ width: `${Math.min(100, Math.max(0, s.neuralTtsProgress || 0))}%` }}
                      />
                    </div>
                    <div className="flex items-center justify-between text-xs text-[var(--ink-soft)]">
                      <span>Downloading {s.neuralTtsProgress || 0}%…</span>
                      <GlassButton
                        variant="ghost"
                        className="min-h-8 px-2.5 py-1 text-xs"
                        onClick={onCancelNeuralTtsDownload}
                      >
                        Cancel
                      </GlassButton>
                    </div>
                  </div>
                ) : (
                  <div className="flex flex-wrap gap-2">
                    {pack.downloaded ? (
                      <>
                        {!isSelected ? (
                          <GlassButton
                            variant="primary"
                            className="min-h-9 px-3 py-1 text-xs"
                            disabled={Boolean(s.neuralTtsDownloading)}
                            onClick={() => onSelectNeuralTtsPack(pack.id)}
                          >
                            Use Voice
                          </GlassButton>
                        ) : null}
                        <GlassButton
                          variant="secondary"
                          className="min-h-9 px-3 py-1 text-xs"
                          disabled={Boolean(s.neuralTtsDownloading)}
                          onClick={() => onTestVoiceSource(pack.id)}
                        >
                          Test Voice
                        </GlassButton>
                        <GlassButton
                          variant="danger"
                          className="min-h-9 px-3 py-1 text-xs"
                          disabled={Boolean(s.neuralTtsDownloading)}
                          onClick={() => onRemoveNeuralTtsPack(pack.id)}
                        >
                          Remove
                        </GlassButton>
                      </>
                    ) : (
                      <GlassButton
                        variant="primary"
                        className="min-h-9 px-3 py-1 text-xs"
                        disabled={Boolean(s.neuralTtsDownloading)}
                        onClick={() => onDownloadNeuralTtsPack(pack.id)}
                      >
                        Download ({pack.sizeLabel})
                      </GlassButton>
                    )}
                  </div>
                )}
              </div>
            );
          })}
        </div>

        <div className="flex flex-wrap gap-2 pt-1">
          <GlassButton
            variant="secondary"
            className="min-h-10 px-3.5 text-xs"
            disabled={Boolean(s.neuralTtsDownloading)}
            onClick={onImportLocalVoice}
          >
            Import Local Voice (.zip / .tar.bz2)
          </GlassButton>
        </div>

        {/* Microsoft Edge Neural TTS Configuration */}
        <div
          data-section="edge-tts"
          className={`space-y-2.5 rounded-2xl border p-3 ${
            selectedTtsId === 'edge-neural'
              ? 'border-[var(--accent)]/50 bg-[var(--accent-soft)]/35'
              : 'border-[var(--glass-border)] bg-[var(--input-bg)]/50'
          }`}
        >
          <div className="flex items-center justify-between gap-2">
            <div>
              <div className="text-sm font-semibold text-[var(--ink)]">Microsoft Edge Neural TTS</div>
              <div className="text-[11px] text-[var(--ink-muted)]">
                Natural Hinglish, Hindi & English voices streamed on demand.
              </div>
            </div>
            {selectedTtsId === 'edge-neural' ? (
              <span className="shrink-0 rounded-full bg-[var(--accent-soft)] px-2.5 py-0.5 text-[11px] font-semibold text-[var(--accent)]">
                Active
              </span>
            ) : null}
          </div>

          <label htmlFor="edge-tts-voice-picker" className="block text-xs font-medium text-[var(--ink-soft)]">
            Edge Neural Voice
          </label>
          <select
            id="edge-tts-voice-picker"
            aria-label="Edge Neural Voice"
            value={selectedEdgeVoice}
            onChange={e => onSelectEdgeTtsVoice(e.target.value)}
            className="glass-input min-h-11 w-full rounded-2xl px-3.5 py-2 text-sm"
          >
            {edgeVoices.map(v => (
              <option key={v.name} value={v.name}>
                {v.displayName || v.name} ({v.locale})
              </option>
            ))}
          </select>

          <div className="flex flex-wrap gap-2">
            {selectedTtsId !== 'edge-neural' ? (
              <GlassButton
                variant="primary"
                className="min-h-9 px-3 py-1 text-xs"
                onClick={() => onSelectNeuralTtsPack('edge-neural')}
              >
                Use Edge Neural
              </GlassButton>
            ) : null}
            <GlassButton
              variant="secondary"
              className="min-h-9 px-3 py-1 text-xs"
              onClick={onFetchEdgeTtsVoices}
            >
              Refresh Voices
            </GlassButton>
            <GlassButton
              variant="secondary"
              className="min-h-9 px-3 py-1 text-xs"
              onClick={() => onTestVoiceSource('edge-neural')}
            >
              Test Voice
            </GlassButton>
          </div>
        </div>

        {/* Custom TTS API Configuration */}
        <div
          data-section="custom-tts"
          className={`space-y-2.5 rounded-2xl border p-3 ${
            selectedTtsId === 'custom-api'
              ? 'border-[var(--accent)]/50 bg-[var(--accent-soft)]/35'
              : 'border-[var(--glass-border)] bg-[var(--input-bg)]/50'
          }`}
        >
          <div className="flex items-center justify-between gap-2">
            <div>
              <div className="text-sm font-semibold text-[var(--ink)]">Custom TTS API</div>
              <div className="text-[11px] text-[var(--ink-muted)]">
                OpenAI-compatible speech endpoint with Vault-encrypted API key storage.
              </div>
            </div>
            {selectedTtsId === 'custom-api' ? (
              <span className="shrink-0 rounded-full bg-[var(--accent-soft)] px-2.5 py-0.5 text-[11px] font-semibold text-[var(--accent)]">
                Active
              </span>
            ) : null}
          </div>

          <div className="space-y-2">
            <div>
              <label htmlFor="custom-tts-endpoint" className="mb-1 block text-xs font-medium text-[var(--ink-soft)]">
                Endpoint URL
              </label>
              <input
                id="custom-tts-endpoint"
                type="text"
                aria-label="Custom TTS Endpoint URL"
                value={customEndpoint}
                onChange={e => setCustomEndpoint(e.target.value)}
                placeholder="API endpoint URL (host:8880/v1/audio/speech)"
                className="glass-input min-h-11 w-full rounded-2xl px-3.5 py-2 text-sm"
              />
            </div>

            <div>
              <div className="mb-1 flex items-center justify-between gap-2">
                <label htmlFor="custom-tts-api-key" className="text-xs font-medium text-[var(--ink-soft)]">
                  API Key (Encrypted)
                </label>
                {s.customTtsHasApiKey ? (
                  <span className="text-[11px] font-medium text-[var(--accent)]">
                    Saved {s.customTtsKeyHint || '••••'}
                  </span>
                ) : null}
              </div>
              <div className="flex items-center gap-2">
                <input
                  id="custom-tts-api-key"
                  type="password"
                  aria-label="Custom TTS API Key"
                  value={customApiKey}
                  onChange={e => setCustomApiKey(e.target.value)}
                  placeholder={s.customTtsHasApiKey ? 'Enter new key to replace saved key' : 'Optional Bearer API key'}
                  className="glass-input min-h-11 flex-1 rounded-2xl px-3.5 py-2 text-sm"
                />
                {s.customTtsHasApiKey ? (
                  <GlassButton
                    variant="ghost"
                    className="min-h-10 shrink-0 px-3 text-xs"
                    onClick={() =>
                      onSaveCustomTtsConfig(customEndpoint, '', customModel, customVoice, customFormat, true)
                    }
                  >
                    Clear Key
                  </GlassButton>
                ) : null}
              </div>
            </div>

            <div className="grid grid-cols-2 gap-2">
              <div>
                <label htmlFor="custom-tts-model" className="mb-1 block text-xs font-medium text-[var(--ink-soft)]">
                  Model
                </label>
                <input
                  id="custom-tts-model"
                  type="text"
                  aria-label="Custom TTS Model"
                  value={customModel}
                  onChange={e => setCustomModel(e.target.value)}
                  placeholder="tts-1"
                  className="glass-input min-h-11 w-full rounded-2xl px-3.5 py-2 text-sm"
                />
              </div>
              <div>
                <label htmlFor="custom-tts-voice" className="mb-1 block text-xs font-medium text-[var(--ink-soft)]">
                  Voice
                </label>
                <input
                  id="custom-tts-voice"
                  type="text"
                  aria-label="Custom TTS Voice"
                  value={customVoice}
                  onChange={e => setCustomVoice(e.target.value)}
                  placeholder="alloy"
                  className="glass-input min-h-11 w-full rounded-2xl px-3.5 py-2 text-sm"
                />
              </div>
            </div>

            <div>
              <label htmlFor="custom-tts-format" className="mb-1 block text-xs font-medium text-[var(--ink-soft)]">
                Audio Format
              </label>
              <select
                id="custom-tts-format"
                aria-label="Custom TTS Format"
                value={customFormat}
                onChange={e => setCustomFormat(e.target.value)}
                className="glass-input min-h-11 w-full rounded-2xl px-3.5 py-2 text-sm"
              >
                <option value="mp3">mp3</option>
                <option value="wav">wav</option>
                <option value="pcm">pcm</option>
              </select>
            </div>
          </div>

          <div className="flex flex-wrap gap-2 pt-1">
            <GlassButton
              variant="primary"
              className="min-h-9 px-3.5 py-1 text-xs"
              onClick={() =>
                onSaveCustomTtsConfig(customEndpoint, customApiKey, customModel, customVoice, customFormat, false)
              }
            >
              Save API Config
            </GlassButton>
            {selectedTtsId !== 'custom-api' ? (
              <GlassButton
                variant="secondary"
                className="min-h-9 px-3 py-1 text-xs"
                onClick={() => onSelectNeuralTtsPack('custom-api')}
              >
                Use Custom API
              </GlassButton>
            ) : null}
            <GlassButton
              variant="secondary"
              className="min-h-9 px-3 py-1 text-xs"
              onClick={() => onTestVoiceSource('custom-api')}
            >
              Test Custom API
            </GlassButton>
          </div>
        </div>

        {s.neuralTtsStatus ? <p className="text-xs text-[var(--accent)]">{s.neuralTtsStatus}</p> : null}

        <GlassSlider
          label="Speaking speed"
          min={0.85}
          max={1.35}
          step={0.05}
          value={ttsSpeed}
          valueLabel={`${ttsSpeed.toFixed(2)}x`}
          onChange={onSetTtsSpeed}
        />

        <div className="space-y-2 pt-1">
          <label htmlFor="tts-voice-picker" className="block text-xs font-medium text-[var(--ink-soft)]">
            System TTS Fallback Voice Selection
          </label>
          {voices.length === 0 ? (
            <p className="text-xs text-[var(--ink-muted)]">
              Install Hindi or English voice data in Android text-to-speech settings for local playback.
            </p>
          ) : (
            <>
              <select
                id="tts-voice-picker"
                aria-label="Offline Voice Selection"
                value={s.ttsSelectedVoice || ''}
                onChange={e => onSelectTtsVoice(e.target.value)}
                className="glass-input min-h-12 w-full rounded-2xl px-3.5 py-2 text-sm"
              >
                <option value="">Automatic Hindi/English</option>
                {voices.map(v => (
                  <option key={v.name} value={v.name}>
                    {v.displayName || `${v.language} · ${v.name}`}
                  </option>
                ))}
              </select>
              <GlassButton
                variant="secondary"
                className="min-h-11 px-4 text-xs"
                onClick={() => onPlayTtsSample(s.ttsSelectedVoice || '')}
              >
                <VolumeIcon size={14} />
                <span>Play sample</span>
              </GlassButton>
            </>
          )}
        </div>
      </GlassCard>
    </div>
  );
}

export default function SettingsScreen({
  state,
  subView = 'settings',
  ttsVoices,
  reducedMotion,
  onNavigate,
  onSetNight,
  onSetOrbStyle,
  onOpenLiveVoice,
  onOpenCatalog,
  onTestReminderVoice,
  onRequestExactAlarm,
  onRequestNotifications,
  onRequestBatteryOptimization,
  onOpenClearChat,
  onOpenNotificationSettings,
  voiceStudioHandlers,
}) {
  const s = state.settings || {};
  const orbStyles = Array.isArray(state.allOrbStyles) && state.allOrbStyles.length > 0
    ? state.allOrbStyles
    : ALL_ORB_STYLES;
  const isVoiceStudio = subView === 'voice-studio';

  if (isVoiceStudio) {
    return (
      <div className="tab-enter mx-auto flex w-full max-w-[680px] flex-col gap-3.5 px-4 pb-6 pt-2">
        <SectionHeader
          title="Voice Studio"
          right={
            <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={() => onNavigate('settings')}>
              Back to Settings
            </GlassButton>
          }
        />
        <VoiceStudioSection
          state={state}
          ttsVoices={ttsVoices}
          onRequestExactAlarm={onRequestExactAlarm}
          onOpenNotificationSettings={onOpenNotificationSettings}
          {...voiceStudioHandlers}
        />
      </div>
    );
  }

  return (
    <div className="tab-enter mx-auto flex w-full max-w-[680px] flex-col gap-3.5 px-4 pb-6 pt-2">
      <SectionHeader
        title="Settings"
        right={
          <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={() => onNavigate('voice-studio')}>
            Voice Studio
          </GlassButton>
        }
      />

      {/* Local Private AI & Live Voice Summary */}
      <GlassCard className="space-y-2.5">
        <h3 className="text-base font-semibold text-[var(--ink)]">100% Local Private AI + Live Voice</h3>
        <p className="whitespace-pre-line text-xs leading-relaxed text-[var(--ink-soft)]">
          {`STT: ${s.sttSummary || 'Instant System Mic'} · VAD: Silero ONNX\nTTS: ${s.ttsSummary || 'Fast Built-In Phone Voice (Hindi/English)'}\nBrain: ${s.brainSummary || 'Encrypted Local Offline Brain'}`}
        </p>
        <div className="flex flex-wrap gap-2">
          <GlassButton variant="primary" className="min-h-10 px-3.5 text-xs" onClick={onOpenLiveVoice}>
            Live Voice
          </GlassButton>
          <GlassButton variant="secondary" className="min-h-10 px-3.5 text-xs" onClick={() => onNavigate('voice-studio')}>
            Voice Studio
          </GlassButton>
          <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={onOpenCatalog}>
            Capabilities
          </GlassButton>
          <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={() => onNavigate('reminders')}>
            Reminders
          </GlassButton>
        </div>
      </GlassCard>

      {/* Appearance & Orb Picker */}
      <GlassCard className="space-y-3">
        <div className="flex items-center justify-between gap-2">
          <div>
            <h3 className="text-base font-semibold text-[var(--ink)]">Appearance & Orb Animation</h3>
            <p className="text-xs text-[var(--ink-muted)]">
              {state.night ? 'Polar Night (Dark Glass)' : 'Glacier Pearl (Light Glass)'}
            </p>
          </div>
          <GlassButton
            variant="secondary"
            className="min-h-10 px-3.5 text-xs"
            onClick={() => onSetNight(!state.night)}
          >
            {state.night ? <SunIcon size={15} /> : <MoonIcon size={15} />}
            <span>{state.night ? 'Light theme' : 'Dark theme'}</span>
          </GlassButton>
        </div>

        <div className="grid grid-cols-3 gap-2">
          {orbStyles.map(styleName => {
            const active = state.orbStyle === styleName;
            return (
              <button
                key={styleName}
                type="button"
                aria-pressed={active}
                onClick={() => onSetOrbStyle(styleName)}
                className={`pressable flex min-h-12 flex-col items-center justify-center gap-1 rounded-2xl p-2 text-xs font-medium ${
                  active
                    ? 'glass-surface glass-surface-selected text-[var(--accent)] font-semibold'
                    : 'glass-surface text-[var(--ink-soft)]'
                }`}
              >
                <ThinkingOrb
                  size={28}
                  style={styleName}
                  animated={active}
                  night={Boolean(state.night)}
                  reducedMotion={reducedMotion}
                />
                <span>{styleName}</span>
              </button>
            );
          })}
        </div>
      </GlassCard>

      {/* Proactive 3-Permission Check Card */}
      <ProactivePermissionCard
        settings={s}
        onRequestNotifications={onRequestNotifications}
        onRequestExactAlarm={onRequestExactAlarm}
        onRequestBatteryOptimization={onRequestBatteryOptimization}
      />

      {/* Spoken Reminders Card */}
      <GlassCard className="space-y-2.5">
        <h3 className="text-base font-semibold text-[var(--ink)]">Spoken reminders</h3>
        <div className="flex flex-wrap gap-2">
          <GlassButton variant="secondary" className="min-h-10 px-3.5 text-xs" onClick={onTestReminderVoice}>
            <VolumeIcon size={14} />
            <span>Test reminder voice</span>
          </GlassButton>
        </div>
        {s.reminderPlaybackResult ? (
          <p className="text-xs font-medium text-[var(--accent)]">{s.reminderPlaybackResult}</p>
        ) : null}
        <p className="text-xs text-[var(--ink-soft)]">
          Try: “2:00 PM daily medicine” or “4:00 PM spiral binding”. Manage reminders in Tasks & Reminders.
        </p>
        <div className="h-px bg-[var(--divider)]" />
        <SilentModeComingSoonRow />
      </GlassCard>

      {/* Privacy & Local Storage */}
      <GlassCard className="space-y-2.5">
        <h3 className="text-base font-semibold text-[var(--ink)]">Privacy & Local Storage</h3>
        <p className="text-xs leading-relaxed text-[var(--ink-soft)]">
          All tasks, memories, learned style, and voice inference stay AES-GCM encrypted on this device with zero cloud API calls.
        </p>
        <div className="flex flex-wrap gap-2">
          <GlassButton
            variant="danger"
            className="min-h-10 px-3.5 text-xs"
            disabled={Boolean(state.busy)}
            onClick={onOpenClearChat}
          >
            Clear chat history
          </GlassButton>
          <GlassButton variant="ghost" className="min-h-10 px-3.5 text-xs" onClick={onOpenNotificationSettings}>
            Notification settings
          </GlassButton>
        </div>
      </GlassCard>
    </div>
  );
}
