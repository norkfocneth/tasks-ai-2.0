import React, { useEffect, useMemo, useState } from 'react';
import { scrollFocusedFieldIntoView } from '../bridge/nativeBridge.js';
import { GlassButton, GlassCard } from '../components/GlassPrimitives.jsx';
import { CloseIcon, SearchIcon } from '../components/Icons.jsx';
import ThinkingOrb from '../components/ThinkingOrb.jsx';
import {
  computeNextDailyWallClockMillis,
  formatTimestamp,
  parseLocalDateTimeInputs,
  toLocalDateInputValue,
  toLocalTimeInputValue,
} from '../utils/formatters.js';

function ModalFrame({ title, onClose, children, maxWidth = 'max-w-[460px]' }) {
  return (
    <div
      className="fixed inset-0 z-50 flex items-end justify-center bg-black/40 p-0 backdrop-blur-xs sm:items-center sm:p-4"
      role="dialog"
      aria-modal="true"
      aria-label={title}
      onClick={onClose}
    >
      <div
        className={`glass-sheet modal-enter modal-scroll-safe max-h-[88vh] w-full ${maxWidth} overflow-y-auto rounded-t-[28px] p-5 space-y-3 sm:rounded-[28px]`}
        onClick={e => e.stopPropagation()}
      >
        <div className="flex items-center justify-between gap-2">
          <h2 className="text-lg font-bold text-[var(--ink)]">{title}</h2>
          {onClose ? (
            <button
              type="button"
              onClick={onClose}
              aria-label={`Close ${title}`}
              className="pressable inline-flex h-10 w-10 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--accent-soft)]"
            >
              <CloseIcon size={17} />
            </button>
          ) : null}
        </div>
        {children}
      </div>
    </div>
  );
}

export function ProactiveAlertModal({
  alert,
  night,
  reducedMotion,
  onComplete,
  onSnooze,
  onPickTime,
  onDismiss,
}) {
  if (!alert) return null;
  return (
    <ModalFrame
      title={alert.isRecurring ? 'Daily Voice Reminder' : 'Proactive Voice Reminder'}
      onClose={() => onDismiss(alert.id)}
    >
      <div className="flex items-center gap-3">
        <ThinkingOrb
          size={36}
          style="Composing"
          animated
          night={night}
          reducedMotion={reducedMotion}
        />
        <span className="rounded-full bg-[var(--rose-soft)] px-2.5 py-1 text-[11px] font-semibold text-[var(--rose)]">
          Repeats every 5 min until completed
        </span>
      </div>

      <div className="space-y-1 py-1">
        <div className="text-xl font-semibold text-[var(--ink)]">{alert.title}</div>
        <div className="tabular-nums text-xs text-[var(--ink-muted)]">{formatTimestamp(alert.due)}</div>
      </div>

      <div className="space-y-2 pt-1">
        <GlassButton variant="primary" className="w-full" onClick={() => onComplete(alert.id)}>
          Done · Thank you
        </GlassButton>
        <div className="grid grid-cols-2 gap-2">
          <GlassButton variant="secondary" onClick={() => onSnooze(alert.id)}>
            Snooze 5 min
          </GlassButton>
          <GlassButton variant="secondary" onClick={() => onPickTime(alert.id)}>
            Pick time
          </GlassButton>
        </div>
      </div>
    </ModalFrame>
  );
}

export function PickDateTimeModal({
  open,
  mode = 'reschedule',
  targetId,
  initialMillis,
  onReschedule,
  onComplete,
  onSnooze,
  onSetAlarm,
  onClose,
}) {
  const defaultMs = initialMillis || Date.now() + 300_000;
  const [dateStr, setDateStr] = useState(() => toLocalDateInputValue(defaultMs));
  const [timeStr, setTimeStr] = useState(() => toLocalTimeInputValue(defaultMs));

  useEffect(() => {
    if (open) {
      const base = initialMillis || Date.now() + 300_000;
      setDateStr(toLocalDateInputValue(base));
      setTimeStr(toLocalTimeInputValue(base));
    }
  }, [open, initialMillis, targetId, mode]);

  if (!open) return null;

  const handleSave = () => {
    if (mode === 'alarm') {
      const tm = /^(\d{1,2}):(\d{2})$/.exec(timeStr);
      if (tm) {
        onSetAlarm(Number(tm[1]), Number(tm[2]), 'Task AI alarm');
        onClose();
      }
      return;
    }
    const dueMillis = parseLocalDateTimeInputs(dateStr, timeStr);
    if (dueMillis != null && targetId != null) {
      onReschedule(targetId, dueMillis);
      onClose();
    }
  };

  return (
    <ModalFrame
      title={mode === 'alarm' ? 'Set Clock Alarm' : 'When should I remind you again?'}
      onClose={onClose}
    >
      <p className="text-xs text-[var(--ink-soft)]">
        {mode === 'alarm'
          ? 'Pick a wall-clock time for your device Clock alarm.'
          : 'Pick a new date and time, or snooze for five minutes.'}
      </p>

      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
        {mode !== 'alarm' ? (
          <div className="space-y-1">
            <label htmlFor="pick-date-input" className="block text-xs font-medium text-[var(--ink-soft)]">
              Date
            </label>
            <input
              id="pick-date-input"
              type="date"
              value={dateStr}
              onFocus={scrollFocusedFieldIntoView}
              onChange={e => setDateStr(e.target.value)}
              className="glass-input min-h-11 w-full rounded-2xl px-3 py-2 text-sm tabular-nums"
            />
          </div>
        ) : null}
        <div className="space-y-1">
          <label htmlFor="pick-time-input" className="block text-xs font-medium text-[var(--ink-soft)]">
            Time
          </label>
          <input
            id="pick-time-input"
            type="time"
            value={timeStr}
            onFocus={scrollFocusedFieldIntoView}
            onChange={e => setTimeStr(e.target.value)}
            className="glass-input min-h-11 w-full rounded-2xl px-3 py-2 text-sm tabular-nums"
          />
        </div>
      </div>

      <div className="flex flex-wrap items-center justify-end gap-2 pt-2">
        {mode !== 'alarm' && targetId != null ? (
          <>
            <GlassButton
              variant="ghost"
              className="min-h-10 px-3 text-xs"
              onClick={() => {
                onComplete(targetId);
                onClose();
              }}
            >
              Done
            </GlassButton>
            <GlassButton
              variant="secondary"
              className="min-h-10 px-3 text-xs"
              onClick={() => {
                onSnooze(targetId);
                onClose();
              }}
            >
              5 more min
            </GlassButton>
          </>
        ) : null}
        <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={onClose}>
          Cancel
        </GlassButton>
        <GlassButton variant="primary" className="min-h-10 px-4 text-xs" onClick={handleSave}>
          {mode === 'alarm' ? 'Open Clock' : 'Save time'}
        </GlassButton>
      </div>
    </ModalFrame>
  );
}

export function ProposalReviewModal({
  proposal,
  settings,
  busy,
  onConfirm,
  onDismiss,
  onRequestExactAlarm,
  onRequestNotifications,
}) {
  if (!proposal) return null;
  const needsVoicePerms =
    proposal.kind === 'Spoken reminder' ||
    proposal.kind === 'Voice alarm' ||
    proposal.kind === 'Move alarm';

  const confirmText =
    proposal.actionLabel ||
    (proposal.kind === 'Alarm'
      ? 'Open Clock'
      : proposal.kind === 'App'
        ? 'Open app'
        : proposal.kind === 'YouTube search'
          ? 'Search'
          : proposal.kind === 'Cancel alarm'
            ? 'Cancel alarm'
            : 'Save');

  return (
    <ModalFrame title={`Review ${String(proposal.kind || 'plan').toLowerCase()}`} onClose={onDismiss}>
      <div className="space-y-1.5">
        {proposal.expectedDue ? (
          <div className="text-xs text-[var(--ink-muted)]">
            Current alarm · {formatTimestamp(proposal.expectedDue)}
          </div>
        ) : null}
        <div className="text-base font-semibold text-[var(--ink)]">{proposal.title}</div>
        {proposal.due ? (
          <div className="tabular-nums text-xs text-[var(--accent)]">{formatTimestamp(proposal.due)}</div>
        ) : null}
        {proposal.recurrenceRule === 'DAILY' ? (
          <span className="inline-block rounded-full bg-[var(--accent-soft)] px-2.5 py-0.5 text-[11px] font-bold text-[var(--accent)]">
            DAILY
          </span>
        ) : null}
      </div>

      {needsVoicePerms && (!settings?.canScheduleExact || !settings?.notificationsEnabled) ? (
        <div className="flex flex-wrap gap-2">
          {!settings?.canScheduleExact ? (
            <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={onRequestExactAlarm}>
              Allow exact alarms
            </GlassButton>
          ) : null}
          {!settings?.notificationsEnabled ? (
            <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={onRequestNotifications}>
              Allow notifications
            </GlassButton>
          ) : null}
        </div>
      ) : null}

      <div className="flex justify-end gap-2 pt-2">
        <GlassButton variant="ghost" onClick={onDismiss}>
          Cancel
        </GlassButton>
        <GlassButton variant="primary" disabled={busy} onClick={onConfirm}>
          {confirmText}
        </GlassButton>
      </div>
    </ModalFrame>
  );
}

export function MemorySetupModal({ open, busy, onSave, onClose }) {
  const [text, setText] = useState('');
  if (!open) return null;
  return (
    <ModalFrame title="Help Task AI know you" onClose={onClose}>
      <p className="text-xs leading-relaxed text-[var(--ink-soft)]">
        What are you studying or building? What goals, interests, deadlines, or work preferences would help me support you? Share only what you want remembered.
      </p>
      <textarea
        rows={4}
        value={text}
        onFocus={scrollFocusedFieldIntoView}
        onChange={e => setText(e.target.value.slice(0, 6000))}
        placeholder="I’m studying…, working toward…, and I prefer…"
        className="glass-input w-full rounded-2xl p-3 text-sm"
      />
      <p className="text-[11px] text-[var(--ink-muted)]">
        Runs 100% encrypted & offline on your phone—paste preferences, style rules, or personal notes to personalize Task AI.
      </p>
      <div className="flex justify-end gap-2">
        <GlassButton variant="ghost" onClick={onClose}>
          Cancel
        </GlassButton>
        <GlassButton
          variant="primary"
          disabled={busy || !text.trim()}
          onClick={() => {
            onSave(text);
            setText('');
            onClose();
          }}
        >
          Save personalized notes
        </GlassButton>
      </div>
    </ModalFrame>
  );
}

export function UniversalPromptModal({ open, promptText, busy, onCopyAgain, onImport, onClose }) {
  const [draft, setDraft] = useState('');
  if (!open) return null;
  return (
    <ModalFrame title="Universal AI Memory Prompt" onClose={onClose} maxWidth="max-w-[540px]">
      <p className="text-xs text-[var(--ink-soft)]">
        Paste this prompt into ChatGPT, Gemini, or Claude, then paste its structured reply below.
      </p>
      <GlassCard className="p-3">
        <pre className="whitespace-pre-wrap font-sans text-xs leading-relaxed text-[var(--ink)]">{promptText}</pre>
      </GlassCard>
      <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={onCopyAgain}>
        Copy prompt again
      </GlassButton>
      <div className="space-y-1">
        <label htmlFor="modal-universal-paste" className="block text-xs font-medium text-[var(--ink-soft)]">
          Paste AI response here
        </label>
        <textarea
          id="modal-universal-paste"
          rows={4}
          value={draft}
          onFocus={scrollFocusedFieldIntoView}
          onChange={e => setDraft(e.target.value.slice(0, 12000))}
          placeholder={'Name: ...\nLanguage & Style: ...\nGoals: ...'}
          className="glass-input w-full rounded-2xl p-3 text-sm"
        />
      </div>
      <div className="flex justify-end gap-2">
        <GlassButton variant="ghost" onClick={onClose}>
          Close
        </GlassButton>
        <GlassButton
          variant="primary"
          disabled={busy || !draft.trim()}
          onClick={() => {
            onImport(draft);
            setDraft('');
            onClose();
          }}
        >
          Import into Local Memory
        </GlassButton>
      </div>
    </ModalFrame>
  );
}

export function StylePromptModal({ open, initialPrompt, busy, onSave, onClose }) {
  const [draft, setDraft] = useState(initialPrompt || '');
  useEffect(() => {
    if (open) setDraft(initialPrompt || '');
  }, [open, initialPrompt]);
  if (!open) return null;
  return (
    <ModalFrame title="Custom Talking Style Prompt" onClose={onClose}>
      <p className="text-xs text-[var(--ink-soft)]">
        Tell Task AI how it should talk to you (tone, Hinglish/English, short replies, slang). Runs 100% offline.
      </p>
      <textarea
        rows={4}
        value={draft}
        onFocus={scrollFocusedFieldIntoView}
        onChange={e => setDraft(e.target.value.slice(0, 800))}
        placeholder="e.g., Talk like my chill Hinglish friend, call me dost, keep replies crisp 1-2 lines."
        className="glass-input w-full rounded-2xl p-3 text-sm"
      />
      <div className="flex justify-end gap-2">
        <GlassButton variant="ghost" onClick={onClose}>
          Cancel
        </GlassButton>
        <GlassButton
          variant="primary"
          disabled={busy}
          onClick={() => {
            onSave(draft);
            onClose();
          }}
        >
          Save style
        </GlassButton>
      </div>
    </ModalFrame>
  );
}

export function QuickEntryModal({ kind, onSave, onClose }) {
  const [title, setTitle] = useState('');
  const [minutes, setMinutes] = useState('10');
  const [dailyTime, setDailyTime] = useState('08:00');

  useEffect(() => {
    if (kind) {
      setTitle('');
      setMinutes('10');
      setDailyTime('08:00');
    }
  }, [kind]);

  if (!kind) return null;

  const isReminder = kind === 'Reminder';
  const isDailyHabit = kind === 'Daily Habit';
  const isMemory = kind === 'Memory';
  const parsedMinutes = Number(minutes);
  const minutesValid = !isReminder || (Number.isFinite(parsedMinutes) && parsedMinutes >= 1 && parsedMinutes <= 525600);
  const dailyValid = !isDailyHabit || computeNextDailyWallClockMillis(dailyTime) !== null;
  const canSave = title.trim().length > 0 && minutesValid && dailyValid;

  const handleSave = () => {
    const cleanTitle = title.trim();
    if (!cleanTitle) return;
    if (isDailyHabit) {
      const dueMillis = computeNextDailyWallClockMillis(dailyTime);
      if (dueMillis == null) return;
      onSave('Spoken reminder', cleanTitle, dueMillis, 'DAILY');
    } else if (isReminder) {
      const dueMillis = Date.now() + parsedMinutes * 60_000;
      onSave('Reminder', cleanTitle, dueMillis, '');
    } else if (isMemory) {
      onSave('Memory', cleanTitle, -1, '');
    } else {
      onSave('Task', cleanTitle, -1, '');
    }
    onClose();
  };

  return (
    <ModalFrame title={kind} onClose={onClose}>
      <div className="space-y-3">
        <div className="space-y-1">
          <label htmlFor="quick-entry-title" className="block text-xs font-medium text-[var(--ink-soft)]">
            {isMemory ? 'Remember this' : 'Title'}
          </label>
          <input
            id="quick-entry-title"
            type="text"
            value={title}
            onFocus={scrollFocusedFieldIntoView}
            onChange={e => setTitle(e.target.value.slice(0, 250))}
            placeholder={isDailyHabit ? 'e.g., Take vitamin D' : isMemory ? 'e.g., Prefer short Hinglish replies' : 'Title'}
            className="glass-input min-h-11 w-full rounded-2xl px-3.5 py-2 text-sm"
          />
        </div>

        {isReminder ? (
          <div className="space-y-1">
            <label htmlFor="quick-entry-minutes" className="block text-xs font-medium text-[var(--ink-soft)]">
              Remind me in minutes
            </label>
            <input
              id="quick-entry-minutes"
              type="number"
              min={1}
              max={525600}
              value={minutes}
              onFocus={scrollFocusedFieldIntoView}
              onChange={e => setMinutes(e.target.value.slice(0, 6))}
              className="glass-input min-h-11 w-full rounded-2xl px-3.5 py-2 text-sm tabular-nums"
            />
          </div>
        ) : null}

        {isDailyHabit ? (
          <div className="space-y-1">
            <label htmlFor="quick-entry-daily-time" className="block text-xs font-medium text-[var(--ink-soft)]">
              Daily wall-clock time (HH:mm)
            </label>
            <input
              id="quick-entry-daily-time"
              type="time"
              required
              value={dailyTime}
              onFocus={scrollFocusedFieldIntoView}
              onChange={e => setDailyTime(e.target.value)}
              className="glass-input min-h-11 w-full rounded-2xl px-3.5 py-2 text-sm tabular-nums"
            />
            <p className="text-[11px] text-[var(--ink-muted)]">
              Repeats every day at this time and rolls to tomorrow automatically when marked Done.
            </p>
          </div>
        ) : null}
      </div>

      <div className="flex justify-end gap-2 pt-2">
        <GlassButton variant="ghost" onClick={onClose}>
          Cancel
        </GlassButton>
        <GlassButton variant="primary" disabled={!canSave} onClick={handleSave}>
          Save
        </GlassButton>
      </div>
    </ModalFrame>
  );
}

export function AppPickerModal({ open, initialQuery, apps, onLaunchApp, onClose }) {
  const [query, setQuery] = useState(initialQuery || '');
  useEffect(() => {
    if (open) setQuery(initialQuery || '');
  }, [open, initialQuery]);

  const filtered = useMemo(() => {
    const list = Array.isArray(apps) ? apps : [];
    const q = query.trim().toLowerCase();
    if (!q) return list;
    return list.filter(
      a =>
        String(a.label || '').toLowerCase().includes(q) ||
        String(a.packageName || '').toLowerCase().includes(q),
    );
  }, [apps, query]);

  if (!open) return null;

  return (
    <ModalFrame title="Open app" onClose={onClose}>
      <div className="relative">
        <SearchIcon
          size={16}
          className="pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2 text-[var(--ink-muted)]"
        />
        <input
          type="search"
          aria-label="Search installed apps"
          value={query}
          onFocus={scrollFocusedFieldIntoView}
          onChange={e => setQuery(e.target.value)}
          placeholder="Search installed apps"
          className="glass-input min-h-11 w-full rounded-2xl py-2 pl-10 pr-3.5 text-sm"
        />
      </div>

      <div className="max-h-60 space-y-1.5 overflow-y-auto pt-1">
        {filtered.length === 0 ? (
          <p className="text-xs text-[var(--ink-muted)]">No matching launcher apps.</p>
        ) : (
          filtered.map(app => (
            <button
              key={`${app.packageName}-${app.component}`}
              type="button"
              onClick={() => {
                onLaunchApp(app.packageName, app.component);
                onClose();
              }}
              className="pressable flex min-h-11 w-full items-center justify-between rounded-xl px-3 py-2 text-left text-sm font-medium text-[var(--ink)] hover:bg-[var(--accent-soft)]"
            >
              <span>{app.label}</span>
              <span className="truncate pl-2 text-[11px] text-[var(--ink-muted)]">{app.packageName}</span>
            </button>
          ))
        )}
      </div>

      <div className="flex justify-end pt-1">
        <GlassButton variant="ghost" onClick={onClose}>
          Close
        </GlassButton>
      </div>
    </ModalFrame>
  );
}

export function ClearChatModal({ open, onConfirm, onClose }) {
  if (!open) return null;
  return (
    <ModalFrame title="Delete chat history?" onClose={onClose}>
      <p className="text-sm text-[var(--ink-soft)]">Saved memories and tasks stay on this phone.</p>
      <div className="flex justify-end gap-2 pt-2">
        <GlassButton variant="ghost" onClick={onClose}>
          Cancel
        </GlassButton>
        <GlassButton
          variant="danger"
          onClick={() => {
            onConfirm();
            onClose();
          }}
        >
          Delete chat
        </GlassButton>
      </div>
    </ModalFrame>
  );
}
