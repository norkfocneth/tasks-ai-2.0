import React from 'react';
import { GlassButton, GlassCard, ProactivePermissionCard } from '../components/GlassPrimitives.jsx';
import {
  CalendarIcon,
  ChevronRightIcon,
  CloseIcon,
  InboxIcon,
  PlusIcon,
  TasksIcon,
} from '../components/Icons.jsx';
import ThinkingOrb from '../components/ThinkingOrb.jsx';
import {
  formatHeaderDate,
  formatTimestamp,
  formatWallClock,
  getGreeting,
  isSameLocalDay,
} from '../utils/formatters.js';

const BRIEF_KINDS = new Set(['Exam', 'Assignment', 'Hackathon', 'Task', 'Reminder', 'Voice alarm', 'Spoken reminder']);

export default function HomeScreen({
  state,
  reducedMotion,
  permissionDismissed,
  onDismissPermissionCard,
  onRequestNotifications,
  onRequestExactAlarm,
  onRequestBatteryOptimization,
  onNavigate,
  onOpenLiveVoice,
  onOpenDatesheet,
  onOpenQuickEntry,
  onLockCapture,
  onDismissCapture,
}) {
  const entries = Array.isArray(state.entries) ? state.entries : [];
  const pending = entries
    .filter(e => BRIEF_KINDS.has(e.kind) && !e.done)
    .sort((a, b) => (a.due ?? Number.MAX_SAFE_INTEGER) - (b.due ?? Number.MAX_SAFE_INTEGER) || a.id - b.id);

  const now = new Date();
  const greeting = getGreeting(now.getHours());
  const cleanUser = state.userName?.trim() || null;
  const capturedCommits = Array.isArray(state.capturedCommits) ? state.capturedCommits : [];
  const capturesLocked = state.guardianStats?.capturesLocked || 0;

  return (
    <div className="tab-enter mx-auto flex w-full max-w-[680px] flex-col gap-5 px-5 pb-4 pt-3">
      {/* Centered Open Floating Listening Particle Orb (no confining circle or dome) */}
      <div className="flex flex-col items-center justify-center pt-2 pb-1">
        <button
          type="button"
          onClick={onOpenLiveVoice}
          data-home-orb-stage="open"
          aria-label="Open live local voice conversation"
          className="pressable relative flex items-center justify-center rounded-full p-1 focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--accent)]"
        >
          <ThinkingOrb
            size={168}
            style={state.orbStyle || 'Listening'}
            animated
            night={Boolean(state.night)}
            reducedMotion={reducedMotion}
          />
        </button>
        <span className="mt-2 text-xs font-medium tracking-wide text-[var(--ink-muted)]">
          Tap orb for Live Local Voice
        </span>
      </div>

      {/* Minimalist Date & Greeting */}
      <div className="flex flex-col items-center space-y-1.5 text-center">
        <div className="inline-flex items-center gap-1.5 rounded-full border border-[var(--glass-border)] bg-[var(--accent-soft)] px-3 py-0.5 text-xs font-semibold text-[var(--accent)]">
          <span>{formatHeaderDate(now)}</span>
        </div>
        <h1 className="text-[32px] font-medium leading-[1.12] tracking-[-0.03em] text-[var(--ink)]">
          {cleanUser ? `${greeting}, ${cleanUser}` : greeting}
        </h1>
      </div>

      {/* Consolidated Proactive Permission Check Card (only when missing & not dismissed) */}
      {!permissionDismissed ? (
        <ProactivePermissionCard
          settings={state.settings}
          onlyMissing
          onRequestNotifications={onRequestNotifications}
          onRequestExactAlarm={onRequestExactAlarm}
          onRequestBatteryOptimization={onRequestBatteryOptimization}
          onDismiss={onDismissPermissionCard}
        />
      ) : null}

      {/* Single Compact Translucent Aaj ka Brief Card (2-3 next deadlines max) */}
      <GlassCard className="rounded-[28px] px-4 py-3.5">
        <div className="flex items-center justify-between gap-2">
          <div>
            <h2 className="text-[20px] font-bold tracking-[-0.02em] text-[var(--ink)]">Aaj ka Brief</h2>
            <p className="text-xs text-[var(--ink-soft)]">
              {pending.length === 0
                ? 'Apni datesheet ya pehli deadline add karo.'
                : `${pending.length} upcoming ${pending.length === 1 ? 'item' : 'items'}`}
            </p>
          </div>
          <button
            type="button"
            onClick={() => onNavigate('tasks')}
            aria-label="View full brief"
            className="pressable inline-flex h-10 w-10 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--accent-soft)]"
          >
            <ChevronRightIcon size={20} />
          </button>
        </div>

        {pending.length > 0 ? (
          <div className="mt-2.5 space-y-1.5">
            {pending.slice(0, 3).map(entry => {
              const title = String(entry.text || '').split('\n')[0];
              const detail = entry.due
                ? isSameLocalDay(entry.due, now)
                  ? formatWallClock(entry.due)
                  : entry.countdown || formatTimestamp(entry.due)
                : entry.kind;
              return (
                <button
                  key={entry.id}
                  type="button"
                  onClick={() => onNavigate('tasks')}
                  className="pressable flex min-h-10 w-full items-center gap-2.5 rounded-xl px-2 py-1.5 text-left hover:bg-[var(--accent-soft)]"
                >
                  {entry.kind === 'Exam' ? (
                    <CalendarIcon size={16} className="shrink-0 text-[var(--accent)]" />
                  ) : (
                    <TasksIcon size={16} className="shrink-0 text-[var(--accent)]" />
                  )}
                  <span className="flex-1 truncate text-sm font-medium text-[var(--ink)]">{title}</span>
                  {entry.recurrenceRule === 'DAILY' ? (
                    <span className="rounded-full bg-[var(--accent-soft)] px-2 py-0.5 text-[10px] font-bold uppercase tracking-wider text-[var(--accent)]">
                      DAILY
                    </span>
                  ) : null}
                  <span className="tabular-nums shrink-0 text-xs font-semibold text-[var(--rose)]">{detail}</span>
                </button>
              );
            })}
          </div>
        ) : null}

        <div className="my-2.5 h-px bg-[var(--divider)]" />

        <div className="flex flex-wrap items-center gap-2">
          <GlassButton variant="ghost" className="px-2.5 text-xs" onClick={() => onOpenDatesheet('Exam')}>
            <PlusIcon size={15} />
            <span>Add datesheet or deadline</span>
          </GlassButton>
          <GlassButton variant="ghost" className="px-2.5 text-xs" onClick={() => onOpenQuickEntry('Reminder')}>
            <PlusIcon size={15} />
            <span>Quick reminder</span>
          </GlassButton>
        </div>
      </GlassCard>

      {/* Captured Ready to Lock In */}
      {capturedCommits.length > 0 ? (
        <GlassCard className="space-y-2.5">
          <div className="flex items-center gap-2.5">
            <InboxIcon size={18} className="shrink-0 text-[var(--accent)]" />
            <div className="min-w-0 flex-1">
              <div className="text-base font-bold text-[var(--ink)]">
                Captured Ready to Lock In ({capturedCommits.length})
              </div>
              <div className="text-xs text-[var(--ink-muted)]">
                {capturesLocked} locked in from shared messages
              </div>
            </div>
          </div>
          <div className="h-px bg-[var(--divider)]" />
          <div className="space-y-2">
            {capturedCommits.slice(0, 4).map(cap => (
              <div key={cap.id} className="flex items-center gap-2 py-0.5">
                <div className="min-w-0 flex-1">
                  <div className="truncate text-sm font-medium text-[var(--ink)]">{cap.title}</div>
                  <div className="truncate text-xs text-[var(--ink-muted)]">
                    {cap.sourceLabel}
                    {cap.dueMillis ? ` · ${formatTimestamp(cap.dueMillis)}` : ''}
                  </div>
                </div>
                <GlassButton
                  variant="ghost"
                  className="min-h-10 px-3 py-1 text-xs"
                  onClick={() => onLockCapture(cap.id)}
                >
                  Lock In
                </GlassButton>
                <button
                  type="button"
                  aria-label="Dismiss captured item"
                  onClick={() => onDismissCapture(cap.id)}
                  className="pressable inline-flex h-9 w-9 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--rose-soft)]"
                >
                  <CloseIcon size={16} />
                </button>
              </div>
            ))}
          </div>
        </GlassCard>
      ) : null}
    </div>
  );
}
