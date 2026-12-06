import React from 'react';
import { GlassButton, GlassCard, ProactivePermissionCard, SectionHeader } from '../components/GlassPrimitives.jsx';
import { AlarmIcon, BellIcon, CheckIcon, VolumeIcon } from '../components/Icons.jsx';
import { formatTimestamp, formatWallClock } from '../utils/formatters.js';

export function SilentModeComingSoonRow() {
  return (
    <div className="flex min-h-12 items-center justify-between gap-3 py-1">
      <div className="min-w-0 flex-1">
        <div className="text-sm font-medium text-[var(--ink)]">Voice in Silent Mode</div>
        <div className="text-xs text-[var(--ink-muted)]">
          Respects phone silent & DND mode automatically for now
        </div>
      </div>
      <span className="shrink-0 rounded-full border border-[var(--rose)]/45 bg-[var(--rose-soft)] px-2.5 py-1 text-[11px] font-semibold text-[var(--rose)]">
        Coming Soon
      </span>
    </div>
  );
}

export default function RemindersScreen({
  state,
  onTestReminderVoice,
  onRequestExactAlarm,
  onRequestNotifications,
  onRequestBatteryOptimization,
  onCompleteEntry,
  onSnoozeSpoken,
  onOpenReschedule,
  onOpenQuickEntry,
  onOpenAlarmPicker,
}) {
  const entries = Array.isArray(state.entries) ? state.entries : [];
  const settings = state.settings || {};
  const spokenAndDaily = entries.filter(
    e => !e.done && (e.kind === 'Spoken reminder' || e.recurrenceRule === 'DAILY'),
  );
  const voiceAlarms = entries.filter(e => !e.done && e.kind === 'Voice alarm');

  return (
    <div className="tab-enter mx-auto flex w-full max-w-[680px] flex-col gap-3.5 px-4 pb-6 pt-2">
      <SectionHeader
        title="Reminders"
        right={
          <GlassButton variant="ghost" className="min-h-10 px-3 text-xs" onClick={() => onOpenQuickEntry('Daily Habit')}>
            + Daily Habit
          </GlassButton>
        }
      />

      {/* Voice Test & Permissions */}
      <GlassCard className="space-y-3">
        <div className="flex items-center gap-2">
          <VolumeIcon size={18} className="text-[var(--accent)]" />
          <h3 className="text-base font-semibold text-[var(--ink)]">Spoken reminders & permissions</h3>
        </div>
        <p className="text-xs text-[var(--ink-soft)]">
          Try: “2:00 PM daily medicine” or “4:00 PM spiral binding”. Active reminders repeat every 5 min until completed.
        </p>

        <div className="flex flex-wrap items-center gap-2">
          <GlassButton variant="primary" className="min-h-11 px-4 text-xs" onClick={onTestReminderVoice}>
            <VolumeIcon size={15} />
            <span>Test reminder voice</span>
          </GlassButton>
          <GlassButton variant="secondary" className="min-h-11 px-3 text-xs" onClick={onOpenAlarmPicker}>
            <AlarmIcon size={15} />
            <span>Set Clock Alarm</span>
          </GlassButton>
        </div>

        {settings.reminderPlaybackResult ? (
          <div className="rounded-xl bg-[var(--accent-soft)] px-3 py-2 text-xs font-medium text-[var(--accent)]">
            {settings.reminderPlaybackResult}
          </div>
        ) : null}

        <div className="h-px bg-[var(--divider)]" />
        <SilentModeComingSoonRow />
      </GlassCard>

      {/* Proactive 3-Permission Check Card */}
      <ProactivePermissionCard
        settings={settings}
        onRequestNotifications={onRequestNotifications}
        onRequestExactAlarm={onRequestExactAlarm}
        onRequestBatteryOptimization={onRequestBatteryOptimization}
      />

      {/* Active Spoken Reminders & Daily Habits */}
      <GlassCard className="space-y-2.5">
        <div className="flex items-center justify-between">
          <h3 className="text-base font-semibold text-[var(--ink)]">
            Active Spoken & Daily Habits ({spokenAndDaily.length})
          </h3>
          <BellIcon size={16} className="text-[var(--rose)]" />
        </div>

        {spokenAndDaily.length === 0 ? (
          <p className="text-xs text-[var(--ink-muted)]">No active spoken reminders or daily habits.</p>
        ) : (
          <div className="space-y-2.5">
            {spokenAndDaily.map(entry => {
              const isDaily = entry.recurrenceRule === 'DAILY';
              return (
                <div
                  key={entry.id}
                  className="rounded-2xl border border-[var(--glass-border)] bg-[var(--input-bg)] p-3 space-y-2"
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-sm font-semibold text-[var(--ink)]">{entry.text}</span>
                    {isDaily ? (
                      <span className="rounded-full bg-[var(--accent-soft)] px-2 py-0.5 text-[10px] font-bold uppercase text-[var(--accent)]">
                        DAILY
                      </span>
                    ) : null}
                  </div>
                  <div className="tabular-nums text-xs text-[var(--ink-muted)]">
                    {isDaily && entry.due
                      ? `Daily at ${formatWallClock(entry.due)}`
                      : entry.due
                        ? formatTimestamp(entry.due)
                        : 'Pending'}
                  </div>
                  <div className="flex flex-wrap gap-2">
                    <GlassButton
                      variant="primary"
                      className="min-h-10 px-3 py-1 text-xs"
                      onClick={() => onCompleteEntry(entry.id)}
                    >
                      <CheckIcon size={14} />
                      <span>Done</span>
                    </GlassButton>
                    <GlassButton
                      variant="secondary"
                      className="min-h-10 px-3 py-1 text-xs"
                      onClick={() => onSnoozeSpoken(entry.id)}
                    >
                      <span>Snooze 5 min</span>
                    </GlassButton>
                    <GlassButton
                      variant="ghost"
                      className="min-h-10 px-3 py-1 text-xs"
                      onClick={() => onOpenReschedule(entry.id)}
                    >
                      <span>Pick time</span>
                    </GlassButton>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </GlassCard>

      {/* Voice Alarms */}
      <GlassCard className="space-y-2">
        <h3 className="text-base font-semibold text-[var(--ink)]">Voice Alarms ({voiceAlarms.length})</h3>
        {voiceAlarms.length === 0 ? (
          <p className="text-xs text-[var(--ink-muted)]">
            Ask Task AI: “Set an alarm for tomorrow at 6:30 AM” or “Kal subah 6:30 baje alarm laga do”.
          </p>
        ) : (
          <div className="space-y-2">
            {voiceAlarms.map(alarm => (
              <div
                key={alarm.id}
                className="flex items-center justify-between gap-2 rounded-2xl border border-[var(--glass-border)] bg-[var(--input-bg)] px-3 py-2.5"
              >
                <div className="min-w-0 flex-1">
                  <div className="truncate text-sm font-medium text-[var(--ink)]">{alarm.text}</div>
                  {alarm.due ? (
                    <div className="tabular-nums text-xs text-[var(--ink-muted)]">{formatTimestamp(alarm.due)}</div>
                  ) : null}
                </div>
                <GlassButton
                  variant="ghost"
                  className="min-h-10 px-3 text-xs"
                  onClick={() => onCompleteEntry(alarm.id)}
                >
                  Done
                </GlassButton>
              </div>
            ))}
          </div>
        )}
      </GlassCard>
    </div>
  );
}
