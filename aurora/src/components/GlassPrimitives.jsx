import React, { useId } from 'react';
import {
  AlarmIcon,
  ChatIcon,
  CheckIcon,
  CloseIcon,
  HomeIcon,
  MemoryIcon,
  MicIcon,
  SettingsIcon,
} from './Icons.jsx';

export function GlassCard({ children, className = '', selected = false, onClick, ...props }) {
  const Tag = onClick ? 'button' : 'div';
  return (
    <Tag
      type={onClick ? 'button' : undefined}
      onClick={onClick}
      className={`glass-surface rounded-[28px] p-4 text-left ${
        selected ? 'glass-surface-selected' : ''
      } ${onClick ? 'pressable w-full' : ''} ${className}`}
      {...props}
    >
      {children}
    </Tag>
  );
}

export function GlassButton({
  children,
  variant = 'primary',
  className = '',
  disabled = false,
  onClick,
  type = 'button',
  ...props
}) {
  const styles =
    variant === 'primary'
      ? 'bg-[var(--accent)] text-[var(--accent-ink)] font-semibold shadow-sm'
      : variant === 'danger'
        ? 'bg-[var(--rose-soft)] text-[var(--danger)] border border-[var(--rose)]/35 font-semibold'
        : variant === 'ghost'
          ? 'bg-transparent text-[var(--accent)] hover:bg-[var(--accent-soft)] font-medium'
          : 'glass-surface text-[var(--ink)] font-medium';

  return (
    <button
      type={type}
      disabled={disabled}
      onClick={onClick}
      className={`pressable inline-flex min-h-12 items-center justify-center gap-2 rounded-2xl px-4 py-2.5 text-sm disabled:opacity-45 disabled:pointer-events-none ${styles} ${className}`}
      {...props}
    >
      {children}
    </button>
  );
}

export function GlassPill({ children, active = false, onClick, className = '', ...props }) {
  return (
    <button
      type="button"
      onClick={onClick}
      aria-pressed={active}
      className={`pressable inline-flex min-h-10 shrink-0 items-center gap-1.5 rounded-full px-3.5 py-1.5 text-xs font-semibold transition-colors ${
        active
          ? 'bg-[var(--accent)] text-[var(--accent-ink)] shadow-sm'
          : 'glass-surface text-[var(--ink-soft)]'
      } ${className}`}
      {...props}
    >
      {children}
    </button>
  );
}

export function GlassSwitch({ checked, onChange, disabled = false, label, subtitle }) {
  return (
    <div className="flex min-h-12 items-center justify-between gap-3 py-1">
      <div className="min-w-0 flex-1">
        <div className="text-sm font-medium text-[var(--ink)]">{label}</div>
        {subtitle ? <div className="text-xs text-[var(--ink-muted)] mt-0.5">{subtitle}</div> : null}
      </div>
      <button
        type="button"
        role="switch"
        aria-checked={Boolean(checked)}
        aria-label={label}
        disabled={disabled}
        onClick={() => onChange(!checked)}
        className={`pressable relative inline-flex h-7 w-12 shrink-0 items-center rounded-full border p-0.5 transition-colors disabled:opacity-45 ${
          checked
            ? 'border-[var(--accent)] bg-[var(--accent)]'
            : 'border-[var(--glass-border)] bg-[var(--divider)]'
        }`}
      >
        <span
          className={`inline-block h-5 w-5 rounded-full bg-white shadow transition-transform ${
            checked ? 'translate-x-5' : 'translate-x-0'
          }`}
        />
      </button>
    </div>
  );
}

export function GlassSlider({ label, value, min, max, step = 1, valueLabel, onChange }) {
  return (
    <div className="space-y-2 py-1">
      <div className="flex items-center justify-between gap-2 text-sm">
        <span className="font-medium text-[var(--ink)]">{label}</span>
        <span className="tabular-nums text-xs font-semibold text-[var(--accent)]">{valueLabel ?? value}</span>
      </div>
      <input
        type="range"
        className="arctic-slider"
        aria-label={label}
        min={min}
        max={max}
        step={step}
        value={value}
        onChange={e => onChange(Number(e.target.value))}
      />
    </div>
  );
}

export function SectionHeader({ title, right }) {
  return (
    <div className="flex items-center justify-between gap-3">
      <h2 className="text-[21px] font-semibold tracking-[-0.02em] text-[var(--ink)]">{title}</h2>
      {right}
    </div>
  );
}

export function NoticeToast({ notice, onDismiss }) {
  if (!notice?.message) return null;
  return (
    <div
      role="status"
      aria-live="polite"
      className="pointer-events-auto fixed left-1/2 top-4 z-50 w-[min(92vw,520px)] -translate-x-1/2 modal-enter"
      style={{ top: 'calc(var(--inset-top) + 10px)' }}
    >
      <div className="glass-sheet flex items-center gap-3 rounded-2xl px-4 py-3 shadow-lg">
        <span className="h-2 w-2 shrink-0 rounded-full bg-[var(--accent)]" />
        <p className="flex-1 text-xs font-medium text-[var(--ink)]">{notice.message}</p>
        <button
          type="button"
          onClick={onDismiss}
          aria-label="Dismiss notice"
          className="pressable inline-flex h-8 w-8 items-center justify-center rounded-full text-[var(--ink-muted)]"
        >
          <CloseIcon size={15} />
        </button>
      </div>
    </div>
  );
}

export function ArcGlassContainer({
  children,
  variant = 'dock',
  className = '',
  innerClassName = '',
  role,
}) {
  return (
    <div
      className={`glass-arc-container relative ${className}`}
      data-arc-variant={variant}
    >
      <div role={role} className={`relative z-10 ${innerClassName}`}>
        {children}
      </div>
    </div>
  );
}

export function ProactivePermissionCard({
  settings,
  onRequestNotifications,
  onRequestExactAlarm,
  onRequestBatteryOptimization,
  onDismiss,
  onlyMissing = false,
}) {
  const s = settings || {};
  const checks = [
    {
      id: 'notifications',
      label: 'Notifications',
      detail: 'POST_NOTIFICATIONS · Spoken & repeat alerts',
      granted: s.notificationsEnabled !== false,
      actionLabel: 'Allow',
      onAction: onRequestNotifications,
    },
    {
      id: 'exact-alarm',
      label: 'Exact Alarms',
      detail: 'SCHEDULE_EXACT_ALARM · On-time triggers',
      granted: s.canScheduleExact !== false,
      actionLabel: 'Allow',
      onAction: onRequestExactAlarm,
    },
    {
      id: 'battery',
      label: 'Battery Optimization Unrestricted',
      detail: 'Keeps background voice reminders reliable',
      granted: s.batteryOptimizationUnrestricted !== false,
      actionLabel: 'Fix',
      onAction: onRequestBatteryOptimization,
    },
  ];

  const visibleChecks = onlyMissing ? checks.filter(c => !c.granted) : checks;
  if (onlyMissing && visibleChecks.length === 0) return null;

  const missingCount = checks.filter(c => !c.granted).length;

  return (
    <GlassCard className="space-y-2 py-3" data-permission-card="true">
      <div className="flex items-start justify-between gap-2">
        <div className="flex items-center gap-2">
          <AlarmIcon size={17} className="shrink-0 text-[var(--rose)]" />
          <div>
            <div className="text-sm font-semibold text-[var(--ink)]">
              {missingCount > 0 ? 'Reminder Reliability Check' : 'All Reminder Permissions Ready'}
            </div>
            <div className="text-[11px] text-[var(--ink-muted)]">
              {missingCount > 0
                ? `${missingCount} permission${missingCount === 1 ? '' : 's'} needed for reliable alarms & voice reminders`
                : 'Notifications, exact alarms & unrestricted battery are enabled'}
            </div>
          </div>
        </div>
        {onDismiss ? (
          <button
            type="button"
            aria-label="Dismiss permission check"
            onClick={onDismiss}
            className="pressable inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--accent-soft)]"
          >
            <CloseIcon size={15} />
          </button>
        ) : null}
      </div>

      <div className="divide-y divide-[var(--divider)]">
        {visibleChecks.map(item => (
          <div
            key={item.id}
            className="flex items-center justify-between gap-3 py-2 first:pt-1 last:pb-0.5"
          >
            <div className="min-w-0 flex-1">
              <div className="truncate text-xs font-semibold text-[var(--ink)]">{item.label}</div>
              <div className="truncate text-[11px] text-[var(--ink-muted)]">{item.detail}</div>
            </div>
            {item.granted ? (
              <span className="inline-flex shrink-0 items-center gap-1 rounded-full bg-[var(--accent-soft)] px-2.5 py-1 text-[11px] font-semibold text-[var(--accent)]">
                <CheckIcon size={12} />
                <span>Granted</span>
              </span>
            ) : (
              <GlassButton
                variant="primary"
                className="min-h-8 shrink-0 px-3.5 py-1 text-xs"
                onClick={item.onAction}
              >
                {item.actionLabel}
              </GlassButton>
            )}
          </div>
        ))}
      </div>
    </GlassCard>
  );
}

const DOCK_TABS = [
  { id: 'home', label: 'Home', Icon: HomeIcon },
  { id: 'chat', label: 'Chat', Icon: ChatIcon },
  { id: 'memory', label: 'Memory', Icon: MemoryIcon },
  { id: 'settings', label: 'Settings', Icon: SettingsIcon },
  { id: 'voice-studio', label: 'Island', Icon: MicIcon },
];

export function GlassDock({ route, onSelect }) {
  return (
    <nav aria-label="Primary navigation" className="mx-auto w-full max-w-[680px] px-3.5 pb-2 pt-0.5">
      <ArcGlassContainer
        variant="dock"
        role="tablist"
        innerClassName="grid grid-cols-5 items-center gap-1 px-1.5 py-1.5"
      >
        {DOCK_TABS.map(({ id, label, Icon }) => {
          const active = route === id;
          return (
            <button
              key={id}
              type="button"
              role="tab"
              aria-selected={active}
              onClick={() => onSelect(id)}
              className={`pressable flex min-h-12 flex-col items-center justify-center gap-0.5 rounded-[24px] px-1 py-1 text-[11px] font-medium focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--accent)] ${
                active
                  ? 'glass-surface glass-surface-selected text-[var(--accent)] font-semibold'
                  : 'text-[var(--ink-muted)]'
              }`}
            >
              <Icon size={18} />
              <span className="truncate leading-tight">{label}</span>
            </button>
          );
        })}
      </ArcGlassContainer>
    </nav>
  );
}
