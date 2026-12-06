import React, { useMemo, useState } from 'react';
import { GlassButton, GlassCard, GlassPill, SectionHeader } from '../components/GlassPrimitives.jsx';
import { BellIcon, CalendarIcon, CheckIcon, PlusIcon, TasksIcon } from '../components/Icons.jsx';
import { formatTimestamp, formatWallClock } from '../utils/formatters.js';

const FILTERS = [
  { id: 'all', label: 'All' },
  { id: 'daily', label: 'Daily Habits' },
  { id: 'spoken', label: 'Spoken' },
  { id: 'deadlines', label: 'Deadlines' },
  { id: 'tasks', label: 'Tasks' },
  { id: 'done', label: 'Done' },
];

const DEADLINE_KINDS = new Set(['Exam', 'Assignment', 'Hackathon']);
const SPOKEN_KINDS = new Set(['Spoken reminder', 'Voice alarm']);
const TASK_KINDS = new Set(['Task', 'Reminder']);
const ALL_TRACKABLE_KINDS = new Set([...DEADLINE_KINDS, ...SPOKEN_KINDS, ...TASK_KINDS]);

export default function TasksScreen({
  state,
  onOpenQuickEntry,
  onOpenDatesheet,
  onCompleteEntry,
  onSkipEntry,
  onSnoozeSpoken,
  onOpenReschedule,
}) {
  const [filter, setFilter] = useState('all');
  const entries = Array.isArray(state.entries) ? state.entries : [];

  const filtered = useMemo(() => {
    const relevant = entries.filter(e => ALL_TRACKABLE_KINDS.has(e.kind));
    return relevant
      .filter(e => {
        if (filter === 'done') return Boolean(e.done);
        if (e.done) return false;
        if (filter === 'daily') return e.recurrenceRule === 'DAILY';
        if (filter === 'spoken') return SPOKEN_KINDS.has(e.kind) && e.recurrenceRule !== 'DAILY';
        if (filter === 'deadlines') return DEADLINE_KINDS.has(e.kind);
        if (filter === 'tasks') return TASK_KINDS.has(e.kind);
        return true;
      })
      .sort((a, b) => (a.due ?? Number.MAX_SAFE_INTEGER) - (b.due ?? Number.MAX_SAFE_INTEGER) || a.id - b.id);
  }, [entries, filter]);

  return (
    <div className="tab-enter mx-auto flex w-full max-w-[680px] flex-col gap-3.5 px-4 pb-6 pt-2">
      <SectionHeader
        title="Tasks & Habits"
        right={
          <span className="tabular-nums rounded-full bg-[var(--accent-soft)] px-2.5 py-1 text-xs font-semibold text-[var(--accent)]">
            {filtered.length} shown
          </span>
        }
      />

      {/* Quick Action Bar */}
      <div className="flex flex-wrap gap-2">
        <GlassButton variant="secondary" className="min-h-11 px-3 text-xs" onClick={() => onOpenQuickEntry('Add Task')}>
          <PlusIcon size={14} />
          <span>+ Task</span>
        </GlassButton>
        <GlassButton variant="secondary" className="min-h-11 px-3 text-xs" onClick={() => onOpenQuickEntry('Reminder')}>
          <PlusIcon size={14} />
          <span>+ Reminder</span>
        </GlassButton>
        <GlassButton
          variant="secondary"
          className="min-h-11 px-3 text-xs"
          onClick={() => onOpenQuickEntry('Daily Habit')}
        >
          <PlusIcon size={14} />
          <span>+ Daily Habit</span>
        </GlassButton>
        <GlassButton variant="ghost" className="min-h-11 px-3 text-xs" onClick={() => onOpenDatesheet('Exam')}>
          <CalendarIcon size={14} />
          <span>Datesheet / OCR</span>
        </GlassButton>
      </div>

      {/* Filter Pills */}
      <div className="scroll-clean flex gap-2 overflow-x-auto pb-1">
        {FILTERS.map(f => (
          <GlassPill key={f.id} active={filter === f.id} onClick={() => setFilter(f.id)}>
            {f.label}
          </GlassPill>
        ))}
      </div>

      {/* Entries */}
      {filtered.length === 0 ? (
        <GlassCard className="py-6 text-center">
          <p className="text-sm font-medium text-[var(--ink)]">Nothing in this view yet.</p>
          <p className="mt-1 text-xs text-[var(--ink-muted)]">
            Add a daily habit, spoken reminder, task, or scan a datesheet offline.
          </p>
        </GlassCard>
      ) : (
        <div className="space-y-2.5">
          {filtered.map(entry => {
            const isDaily = entry.recurrenceRule === 'DAILY';
            const isSpoken = SPOKEN_KINDS.has(entry.kind);
            const isDeadline = DEADLINE_KINDS.has(entry.kind);
            const isHackathon = entry.kind === 'Hackathon';
            const lines = String(entry.text || '').split('\n');
            const title = lines[0];
            const subtitle = lines.slice(1).join(' · ');

            return (
              <GlassCard key={entry.id} className="space-y-2.5">
                <div className="flex items-start gap-3">
                  <div className="mt-0.5 flex h-9 w-9 shrink-0 items-center justify-center rounded-2xl bg-[var(--accent-soft)] text-[var(--accent)]">
                    {isSpoken || entry.kind === 'Reminder' ? <BellIcon size={17} /> : <TasksIcon size={17} />}
                  </div>

                  <div className="min-w-0 flex-1 space-y-1">
                    <div className="flex flex-wrap items-center gap-1.5">
                      {isDaily ? (
                        <span className="rounded-full bg-[var(--accent-soft)] px-2 py-0.5 text-[10px] font-bold uppercase tracking-wider text-[var(--accent)]">
                          DAILY
                        </span>
                      ) : (
                        <span className="rounded-full bg-[var(--divider)] px-2 py-0.5 text-[10px] font-semibold uppercase tracking-wide text-[var(--ink-muted)]">
                          {entry.kind}
                        </span>
                      )}
                      {isSpoken && !entry.done ? (
                        <span className="rounded-full bg-[var(--rose-soft)] px-2 py-0.5 text-[10px] font-semibold text-[var(--rose)]">
                          Repeats every 5 min
                        </span>
                      ) : null}
                      {isDeadline && entry.countdown ? (
                        <span className="tabular-nums rounded-full bg-[var(--rose-soft)] px-2 py-0.5 text-[10px] font-bold text-[var(--rose)]">
                          {entry.countdown}
                        </span>
                      ) : null}
                    </div>

                    <div className="text-sm font-semibold text-[var(--ink)]">{title}</div>
                    {subtitle ? <div className="text-xs text-[var(--ink-soft)]">{subtitle}</div> : null}

                    <div className="tabular-nums text-xs text-[var(--ink-muted)]">
                      {isDaily && entry.due
                        ? `Every day at ${formatWallClock(entry.due)}`
                        : entry.due
                          ? `${isHackathon ? 'Register by ' : ''}${formatTimestamp(entry.due)}`
                          : entry.kind}
                    </div>

                    {isHackathon && !entry.done && entry.advice ? (
                      <div className="rounded-xl border border-[var(--glass-border)] bg-[var(--accent-soft)] px-3 py-2 text-xs text-[var(--ink-soft)]">
                        {entry.advice}
                      </div>
                    ) : null}
                  </div>

                  {entry.done ? (
                    <span className="rounded-full bg-[var(--accent-soft)] px-2.5 py-1 text-xs font-semibold text-[var(--accent)]">
                      {entry.outcome || 'Done'}
                    </span>
                  ) : null}
                </div>

                {!entry.done ? (
                  <div className="flex flex-wrap items-center gap-2 border-t border-[var(--divider)] pt-2">
                    {isDaily || isSpoken ? (
                      <>
                        <GlassButton
                          variant="primary"
                          className="min-h-10 px-3 py-1.5 text-xs"
                          onClick={() => onCompleteEntry(entry.id)}
                        >
                          <CheckIcon size={14} />
                          <span>Done</span>
                        </GlassButton>
                        <GlassButton
                          variant="secondary"
                          className="min-h-10 px-3 py-1.5 text-xs"
                          onClick={() => onSnoozeSpoken(entry.id)}
                        >
                          <span>Snooze 5 min</span>
                        </GlassButton>
                        <GlassButton
                          variant="ghost"
                          className="min-h-10 px-3 py-1.5 text-xs"
                          onClick={() => onOpenReschedule(entry.id)}
                        >
                          <span>Pick time</span>
                        </GlassButton>
                      </>
                    ) : isHackathon ? (
                      <>
                        <GlassButton
                          variant="primary"
                          className="min-h-10 px-3 py-1.5 text-xs"
                          onClick={() => onCompleteEntry(entry.id)}
                        >
                          <span>Registered</span>
                        </GlassButton>
                        <GlassButton
                          variant="ghost"
                          className="min-h-10 px-3 py-1.5 text-xs"
                          onClick={() => onSkipEntry(entry.id)}
                        >
                          <span>Skip</span>
                        </GlassButton>
                      </>
                    ) : (
                      <>
                        <GlassButton
                          variant="primary"
                          className="min-h-10 px-3 py-1.5 text-xs"
                          onClick={() => onCompleteEntry(entry.id)}
                        >
                          <CheckIcon size={14} />
                          <span>Done</span>
                        </GlassButton>
                        {isDeadline ? (
                          <GlassButton
                            variant="ghost"
                            className="min-h-10 px-3 py-1.5 text-xs"
                            onClick={() => onSkipEntry(entry.id)}
                          >
                            <span>Skip</span>
                          </GlassButton>
                        ) : null}
                      </>
                    )}
                  </div>
                ) : null}
              </GlassCard>
            );
          })}
        </div>
      )}
    </div>
  );
}
