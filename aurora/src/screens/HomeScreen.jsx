import React from 'react';
import { GlassButton, GlassCard, ProactivePermissionCard } from '../components/GlassPrimitives.jsx';
import {
  CalendarIcon,
  ChevronRightIcon,
  CloseIcon,
  InboxIcon,
  MicIcon,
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
  const nextEntry = pending[0] || null;
  const nextTimeLabel = nextEntry?.due
    ? isSameLocalDay(nextEntry.due, now)
      ? formatWallClock(nextEntry.due)
      : nextEntry.countdown || formatTimestamp(nextEntry.due)
    : nextEntry?.kind || 'Ready';

  return (
    <div className="tab-enter mx-auto flex w-full max-w-[680px] flex-col gap-3 px-5 pb-3 pt-1">
      {/* Centered Open Floating Listening Particle Orb (no confining circle or dome) */}
      <div className="flex flex-col items-center justify-center pt-0.5">
        <button
          type="button"
          onClick={onOpenLiveVoice}
          data-home-orb-stage="open"
          aria-label="Open live local voice conversation"
          className="pressable relative flex items-center justify-center rounded-full p-0.5 focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--accent)]"
        >
          <ThinkingOrb
            size={134}
            style={state.orbStyle || 'Listening'}
            animated
            night={Boolean(state.night)}
            reducedMotion={reducedMotion}
          />
        </button>
        <span className="mt-1 text-[11px] font-medium tracking-wide text-[var(--ink-muted)]">
          Tap orb for Live Local Voice
        </span>
      </div>

      {/* Editorial Date & Display Greeting matching reference video rhythm */}
      <div className="flex flex-col items-center space-y-0.5 text-center">
        <div className="text-xs font-semibold tracking-wide text-[var(--ink-muted)]">
          {formatHeaderDate(now)}
        </div>
        <h1 className="text-[30px] font-medium leading-[1.1] tracking-[-0.03em] text-[var(--ink)]">
          {cleanUser ? (
            <>
              <span>{greeting},</span>{' '}
              <span className="font-semibold">{cleanUser}</span>
            </>
          ) : (
            greeting
          )}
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

      {/* Layered Translucent Frosted Glass Card (matching reference Flight Card architecture) */}
      <GlassCard className="overflow-hidden rounded-[30px] p-0">
        {/* Upper Chamber */}
        <div className="px-4 pb-3 pt-3.5">
          <div className="flex items-start justify-between gap-3">
            <div className="min-w-0 flex-1">
              <h2 className="text-[20px] font-semibold tracking-[-0.02em] text-[var(--ink)]">
                Aaj ka Brief
              </h2>
              <p className="mt-0.5 text-xs text-[var(--ink-soft)]">
                {pending.length === 0
                  ? 'Apni datesheet ya pehli deadline add karo.'
                  : `${pending.length} upcoming ${pending.length === 1 ? 'item' : 'items'}`}
              </p>
            </div>

            {/* Overlapping Twin Status Badges + Chevron */}
            <div className="flex items-center gap-1.5">
              <div className="flex items-center -space-x-2" aria-hidden="true">
                <span className="inline-flex h-8 w-8 items-center justify-center rounded-full border border-[var(--glass-border)] bg-[var(--glass-subpanel)] text-[var(--ink)] shadow-xs">
                  <CalendarIcon size={14} />
                </span>
                <span className="tabular-nums inline-flex h-8 w-8 items-center justify-center rounded-full bg-[var(--accent)] text-xs font-bold text-[var(--accent-ink)] shadow-sm">
                  {pending.length}
                </span>
              </div>
              <button
                type="button"
                onClick={() => onNavigate('tasks')}
                aria-label="View full brief"
                className="pressable inline-flex h-9 w-9 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--accent-soft)]"
              >
                <ChevronRightIcon size={18} />
              </button>
            </div>
          </div>

          <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
            <span className="inline-flex items-center gap-1 rounded-full border border-[var(--glass-border)] bg-[var(--glass-subpanel)] px-2.5 py-0.5 text-[11px] font-medium text-[var(--ink-soft)]">
              <span className="h-1.5 w-1.5 rounded-full bg-[var(--accent)]" />
              <span>100% On-device</span>
            </span>
            {nextEntry?.kind ? (
              <span className="rounded-full bg-[var(--accent-soft)] px-2.5 py-0.5 text-[11px] font-semibold text-[var(--accent)]">
                Next: {nextEntry.kind}
              </span>
            ) : null}
          </div>
        </div>

        {/* Lower Recessed Frosted Sub-Chamber */}
        <div className="glass-subpanel border-t border-[var(--divider)] px-4 pb-3 pt-2.5">
          {pending.length > 0 ? (
            <>
              {/* Signature Dotted Curved Timeline Arc (from reference video) */}
              <div className="mb-2 flex items-center justify-between gap-3">
                <div className="min-w-0">
                  <div className="tabular-nums text-[17px] font-semibold tracking-tight text-[var(--ink)]">
                    {formatWallClock(now.getTime())}
                  </div>
                  <div className="text-[10px] font-semibold uppercase tracking-wider text-[var(--ink-muted)]">
                    NOW
                  </div>
                </div>

                <div className="flex flex-1 flex-col items-center px-1">
                  <svg viewBox="0 0 120 22" className="h-5 w-full max-w-[140px]" aria-hidden="true">
                    <circle cx="6" cy="17" r="2.2" fill="var(--ink)" opacity="0.7" />
                    <path
                      d="M 8 17 Q 60 2 112 17"
                      fill="none"
                      stroke="var(--ink-muted)"
                      strokeWidth="1.5"
                      strokeDasharray="3 3"
                      strokeLinecap="round"
                      opacity="0.75"
                    />
                    <circle cx="114" cy="17" r="2.2" fill="var(--accent)" />
                  </svg>
                  <span className="tabular-nums -mt-0.5 text-[10px] font-medium text-[var(--ink-muted)]">
                    {nextEntry?.countdown || `${pending.length} active`}
                  </span>
                </div>

                <div className="min-w-0 text-right">
                  <div className="tabular-nums truncate text-[17px] font-semibold tracking-tight text-[var(--ink)]">
                    {nextTimeLabel}
                  </div>
                  <div className="text-[10px] font-semibold uppercase tracking-wider text-[var(--ink-muted)]">
                    NEXT
                  </div>
                </div>
              </div>

              <div className="space-y-1">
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
                      className="pressable flex min-h-9 w-full items-center gap-2.5 rounded-2xl px-2 py-1 text-left hover:bg-[var(--accent-soft)]"
                    >
                      <span className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-xl bg-[var(--accent-soft)] text-[var(--accent)]">
                        {entry.kind === 'Exam' ? <CalendarIcon size={14} /> : <TasksIcon size={14} />}
                      </span>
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
            </>
          ) : null}

          <div className={`${pending.length > 0 ? 'mt-2 pt-2 border-t border-[var(--divider)]' : ''} flex items-center gap-1.5`}>
            <GlassButton variant="ghost" className="min-h-8 shrink-0 rounded-full px-2.5 py-0.5 text-[11px]" onClick={() => onOpenDatesheet('Exam')}>
              <PlusIcon size={13} />
              <span>Add datesheet or deadline</span>
            </GlassButton>
            <GlassButton variant="ghost" className="min-h-8 shrink-0 rounded-full px-2.5 py-0.5 text-[11px]" onClick={() => onOpenQuickEntry('Reminder')}>
              <PlusIcon size={13} />
              <span>Quick reminder</span>
            </GlassButton>
          </div>
        </div>
      </GlassCard>

      {/* Stacked Secondary Frosted Strip (Captured Ready to Lock In OR Voice Studio shortcut matching video) */}
      {capturedCommits.length > 0 ? (
        <GlassCard className="space-y-2.5 rounded-[26px]">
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
      ) : (
        <GlassCard
          onClick={() => onNavigate('voice-studio')}
          className="relative overflow-hidden rounded-[26px] px-5 py-3.5"
        >
          <div className="flex items-center justify-between gap-3">
            <div className="min-w-0 flex-1">
              <div className="text-[11px] font-medium text-[var(--ink-muted)]">Voice & Local Brain</div>
              <div className="truncate text-sm font-semibold text-[var(--ink)]">
                Voice Studio & Floating Island
              </div>
            </div>
            <span className="inline-flex h-9 w-9 shrink-0 items-center justify-center rounded-full border border-[var(--glass-border)] bg-[var(--glass-subpanel)] text-[var(--ink)]">
              <MicIcon size={15} />
            </span>
          </div>
        </GlassCard>
      )}
    </div>
  );
}
