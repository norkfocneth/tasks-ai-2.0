import React from 'react';
import {
  BellIcon,
  CalendarIcon,
  ChatIcon,
  CloseIcon,
  CompassIcon,
  MemoryIcon,
  MicIcon,
  SettingsIcon,
  SparklesIcon,
  TasksIcon,
  TrophyIcon,
} from '../components/Icons.jsx';
import ThinkingOrb from '../components/ThinkingOrb.jsx';

export default function MenuSheet({
  open,
  night,
  orbStyle,
  reducedMotion,
  onClose,
  onNavigate,
  onOpenCatalog,
  onOpenDatesheet,
  onExploreHackathons,
}) {
  if (!open) return null;

  const items = [
    {
      label: 'Capabilities',
      detail: 'Supported tasks, reminders & voice commands',
      Icon: SparklesIcon,
      action: () => {
        onClose();
        onOpenCatalog();
      },
    },
    {
      label: 'Chat',
      detail: 'Ask, plan or scan a photo offline',
      Icon: ChatIcon,
      action: () => {
        onClose();
        onNavigate('chat');
      },
    },
    {
      label: 'Tasks & Habits',
      detail: 'Daily habits, spoken reminders & deadlines',
      Icon: TasksIcon,
      action: () => {
        onClose();
        onNavigate('tasks');
      },
    },
    {
      label: 'Reminders',
      detail: 'Voice alarms, 5-min follow-ups & permissions',
      Icon: BellIcon,
      action: () => {
        onClose();
        onNavigate('reminders');
      },
    },
    {
      label: 'Memory',
      detail: 'Saved notes, style & prompt import',
      Icon: MemoryIcon,
      action: () => {
        onClose();
        onNavigate('memory');
      },
    },
    {
      label: 'Voice Studio',
      detail: 'Floating Island, Whisper, Local LLMs & Neural TTS',
      Icon: MicIcon,
      action: () => {
        onClose();
        onNavigate('voice-studio');
      },
    },
    {
      label: 'Settings',
      detail: 'Offline voice, reminders and appearance',
      Icon: SettingsIcon,
      action: () => {
        onClose();
        onNavigate('settings');
      },
    },
    {
      label: 'Aaj ka Brief',
      detail: 'Exams, assignments and reminders',
      Icon: CalendarIcon,
      action: () => {
        onClose();
        onNavigate('tasks');
      },
    },
    {
      label: 'Track a hackathon',
      detail: 'Add a registration deadline',
      Icon: TrophyIcon,
      accentRose: true,
      action: () => {
        onClose();
        onOpenDatesheet('Hackathon');
      },
    },
    {
      label: 'Explore hackathons',
      detail: 'Browse opportunities in your browser',
      Icon: CompassIcon,
      action: () => {
        onClose();
        onExploreHackathons();
      },
    },
  ];

  return (
    <div
      className="fixed inset-0 z-40 flex items-end justify-center bg-black/35 backdrop-blur-xs"
      role="dialog"
      aria-modal="true"
      aria-label="Menu"
      onClick={onClose}
    >
      <div
        className="glass-sheet sheet-enter modal-scroll-safe max-h-[88vh] w-full max-w-[640px] overflow-y-auto rounded-t-[30px] px-5 pb-6 pt-4"
        onClick={e => e.stopPropagation()}
      >
        <div className="mb-3 flex items-center justify-between gap-3">
          <div className="flex items-center gap-3">
            <div className="flex h-11 w-11 items-center justify-center rounded-full bg-[var(--accent-soft)]">
              <ThinkingOrb
                size={30}
                style={orbStyle || 'Listening'}
                animated
                night={night}
                reducedMotion={reducedMotion}
              />
            </div>
            <div>
              <div className="text-lg font-bold text-[var(--ink)]">Task AI</div>
              <div className="text-xs text-[var(--ink-muted)]">100% free & encrypted on your phone</div>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close menu"
            className="pressable inline-flex h-11 w-11 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--accent-soft)]"
          >
            <CloseIcon size={18} />
          </button>
        </div>

        <div className="mb-2 h-px bg-[var(--divider)]" />

        <div className="space-y-1">
          {items.map(({ label, detail, Icon, action, accentRose }) => (
            <button
              key={label}
              type="button"
              onClick={action}
              className="pressable flex min-h-12 w-full items-center gap-3.5 rounded-2xl px-3 py-2.5 text-left hover:bg-[var(--accent-soft)]"
            >
              <Icon size={20} className={accentRose ? 'text-[var(--rose)]' : 'text-[var(--accent)]'} />
              <div className="min-w-0 flex-1">
                <div className="text-sm font-semibold text-[var(--ink)]">{label}</div>
                <div className="text-xs text-[var(--ink-muted)]">{detail}</div>
              </div>
            </button>
          ))}
        </div>
      </div>
    </div>
  );
}
