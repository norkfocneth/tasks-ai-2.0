import React, { useState } from 'react';
import { scrollFocusedFieldIntoView } from '../bridge/nativeBridge.js';
import { GlassButton, GlassCard, GlassSwitch, SectionHeader } from '../components/GlassPrimitives.jsx';
import { CopyIcon, PlusIcon, TrashIcon } from '../components/Icons.jsx';

export default function MemoryScreen({
  state,
  onSetStyleLearning,
  onOpenStylePrompt,
  onImportChatFile,
  onResetLocalStyle,
  onCopyUniversalPromptAndOpen,
  onImportPersonalText,
  onOpenQuickMemory,
  onOpenMemorySetup,
  onForgetMemory,
  onOpenCatalog,
}) {
  const [universalImportDraft, setUniversalImportDraft] = useState('');
  const localStyle = state.localStyle || {};
  const busy = Boolean(state.busy);
  const entries = Array.isArray(state.entries) ? state.entries : [];
  const notes = entries.filter(e => e.kind === 'Memory' || e.kind === 'Profile').slice().reverse();

  const toneLabel = localStyle.friendly ? 'Friendly' : 'Neutral / formal';
  const lengthLabel = localStyle.length ? localStyle.length : 'standard';

  return (
    <div className="tab-enter mx-auto flex w-full max-w-[680px] flex-col gap-3.5 px-4 pb-6 pt-2">
      <SectionHeader
        title="Memory"
        right={
          <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={onOpenCatalog}>
            Capabilities
          </GlassButton>
        }
      />

      {/* Reply Style Learning Card */}
      <GlassCard className="space-y-2.5">
        <GlassSwitch
          label="Learn my reply style"
          checked={Boolean(state.styleLearning)}
          onChange={onSetStyleLearning}
        />
        <div className="text-sm font-medium text-[var(--ink)]">
          {toneLabel} · {lengthLabel} replies
        </div>
        {localStyle.address ? (
          <div className="text-xs text-[var(--ink-soft)]">Address you as {localStyle.address}</div>
        ) : null}
        {localStyle.styleSignature ? (
          <div className="text-xs font-medium text-[var(--accent)]">Learned: {localStyle.styleSignature}</div>
        ) : null}
        {localStyle.customPrompt ? (
          <div className="text-xs text-[var(--ink-soft)]">
            Custom prompt: {String(localStyle.customPrompt).slice(0, 120)}
          </div>
        ) : null}

        <div className="flex flex-wrap gap-2 pt-1">
          <GlassButton variant="secondary" className="min-h-10 px-3 text-xs" disabled={busy} onClick={onOpenStylePrompt}>
            Style Prompt
          </GlassButton>
          <GlassButton variant="secondary" className="min-h-10 px-3 text-xs" disabled={busy} onClick={onImportChatFile}>
            Import Chat File
          </GlassButton>
          <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" disabled={busy} onClick={onResetLocalStyle}>
            Reset learned style
          </GlassButton>
        </div>
      </GlassCard>

      {/* Universal AI Memory Prompt Card */}
      <GlassCard className="space-y-2.5">
        <h3 className="text-lg font-semibold text-[var(--ink)]">Universal AI Memory Prompt</h3>
        <p className="text-xs leading-relaxed text-[var(--ink-soft)]">
          Copy our preset prompt into ChatGPT, Gemini, or Claude, then paste the summary here to personalize Task AI 100% offline.
        </p>

        <GlassButton
          variant="primary"
          disabled={busy}
          onClick={onCopyUniversalPromptAndOpen}
          className="w-full sm:w-auto"
        >
          <CopyIcon size={15} />
          <span>To get the prompt, click here</span>
        </GlassButton>

        <div className="space-y-1.5 pt-1">
          <label htmlFor="universal-import-textarea" className="block text-xs font-medium text-[var(--ink-soft)]">
            Paste external AI summary
          </label>
          <textarea
            id="universal-import-textarea"
            rows={4}
            value={universalImportDraft}
            onFocus={scrollFocusedFieldIntoView}
            onChange={e => setUniversalImportDraft(e.target.value.slice(0, 12000))}
            placeholder={'Name: ...\nLanguage & Style: ...\nStudies/Work: ...\nGoals: ...'}
            className="glass-input w-full rounded-2xl p-3 text-sm"
          />
        </div>

        <GlassButton
          variant="secondary"
          disabled={busy || !universalImportDraft.trim()}
          onClick={() => {
            onImportPersonalText(universalImportDraft);
            setUniversalImportDraft('');
          }}
        >
          Import into Local Memory
        </GlassButton>
      </GlassCard>

      {/* Action Buttons */}
      <div className="flex flex-wrap gap-2">
        <GlassButton variant="secondary" className="min-h-11 px-3.5 text-xs" disabled={busy} onClick={onOpenQuickMemory}>
          <PlusIcon size={14} />
          <span>+ Save a memory</span>
        </GlassButton>
        <GlassButton variant="ghost" className="min-h-11 px-3.5 text-xs" disabled={busy} onClick={onOpenMemorySetup}>
          <PlusIcon size={14} />
          <span>+ Add a prompt to know you</span>
        </GlassButton>
      </div>

      {/* Encrypted Memory & Profile Items */}
      {notes.length === 0 ? (
        <GlassCard>
          <p className="text-sm text-[var(--ink-soft)]">
            Save a preference or detail for future encrypted local chats.
          </p>
        </GlassCard>
      ) : (
        <div className="space-y-2.5">
          {notes.map(note => (
            <GlassCard key={note.id} className="flex items-center gap-3">
              <div className="min-w-0 flex-1 space-y-0.5">
                <span className="inline-block rounded-full bg-[var(--accent-soft)] px-2 py-0.5 text-[10px] font-semibold uppercase tracking-wide text-[var(--accent)]">
                  {note.kind}
                </span>
                <p className="text-sm text-[var(--ink)]">{note.text}</p>
              </div>
              <button
                type="button"
                aria-label="Forget memory"
                onClick={() => onForgetMemory(note.id)}
                className="pressable inline-flex h-12 w-12 shrink-0 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--rose-soft)] hover:text-[var(--rose)]"
              >
                <TrashIcon size={17} />
              </button>
            </GlassCard>
          ))}
        </div>
      )}
    </div>
  );
}
