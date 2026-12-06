import React from 'react';
import { scrollFocusedFieldIntoView } from '../bridge/nativeBridge.js';
import { GlassButton, GlassPill } from '../components/GlassPrimitives.jsx';
import { CloseIcon } from '../components/Icons.jsx';
import { formatTimestamp } from '../utils/formatters.js';

const KINDS = ['Exam', 'Assignment', 'Hackathon'];

export default function BriefEditorSheet({
  sheet,
  busy,
  onUpdateSheet,
  onPickFile,
  onSave,
  onClose,
}) {
  if (!sheet) return null;

  const kind = sheet.kind || 'Exam';
  const raw = sheet.raw || '';
  const items = Array.isArray(sheet.items) ? sheet.items : [];
  const parsedCount = Number(sheet.parsedCount ?? items.length);
  const skippedCount = Number(sheet.skippedCount ?? 0);

  return (
    <div
      className="fixed inset-0 z-40 flex items-end justify-center bg-black/40 backdrop-blur-xs sm:items-center"
      role="dialog"
      aria-modal="true"
      aria-label="Review deadlines"
      onClick={() => !busy && onClose()}
    >
      <div
        className="glass-sheet sheet-enter modal-scroll-safe max-h-[90vh] w-full max-w-[560px] overflow-y-auto rounded-t-[30px] p-5 space-y-3 sm:rounded-[28px]"
        onClick={e => e.stopPropagation()}
      >
        <div className="flex items-center justify-between gap-2">
          <h2 className="text-xl font-bold text-[var(--ink)]">Review deadlines</h2>
          <button
            type="button"
            disabled={busy}
            onClick={onClose}
            aria-label="Close deadline editor"
            className="pressable inline-flex h-10 w-10 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--accent-soft)]"
          >
            <CloseIcon size={18} />
          </button>
        </div>

        {/* Kind Tabs */}
        <div className="flex flex-wrap gap-2">
          {KINDS.map(k => (
            <GlassPill key={k} active={kind === k} onClick={() => onUpdateSheet(raw, k)}>
              {kind === k ? `✓ ${k}` : k}
            </GlassPill>
          ))}
        </div>

        <p className="text-xs leading-relaxed text-[var(--ink-soft)]">
          {kind === 'Hackathon'
            ? 'Enter the registration deadline first. After | add the event date, prize, venue or overnight format.'
            : 'One deadline per line. Dates use day/month/year. The default time is 9 AM.'}
        </p>

        <div className="space-y-1.5">
          <label htmlFor="datesheet-editor-textarea" className="block text-xs font-medium text-[var(--ink-soft)]">
            Dates and details
          </label>
          <textarea
            id="datesheet-editor-textarea"
            rows={5}
            value={raw}
            onFocus={scrollFocusedFieldIntoView}
            onChange={e => onUpdateSheet(e.target.value, kind)}
            placeholder={
              kind === 'Hackathon'
                ? 'CodeFest 18/12/2026 5pm | Overnight · ₹50k'
                : 'DBMS exam 12/12/2026 10am'
            }
            className="glass-input w-full rounded-2xl p-3 text-sm"
          />
        </div>

        <GlassButton variant="secondary" disabled={busy} onClick={onPickFile} className="w-full text-xs">
          {busy ? 'Reading…' : 'Scan photo (offline OCR) · import PDF/text'}
        </GlassButton>

        {skippedCount > 0 ? (
          <p className="text-xs font-medium text-[var(--danger)]">
            {skippedCount} lines without a valid future date will be skipped. Edit them above.
          </p>
        ) : null}

        {items.length > 0 && /photo/i.test(raw) ? (
          <p className="text-xs text-[var(--ink-soft)]">
            Offline OCR extracted these dates. Check every subject, date and time before saving reminders.
          </p>
        ) : null}

        {items.length > 0 ? (
          <div className="space-y-1.5 rounded-2xl border border-[var(--glass-border)] bg-[var(--input-bg)] p-3">
            {items.map((item, idx) => (
              <div key={`${item.title}-${idx}`} className="text-xs">
                <div className="font-semibold text-[var(--ink)]">{item.title}</div>
                <div className="tabular-nums text-[var(--ink-muted)]">{formatTimestamp(item.due)}</div>
              </div>
            ))}
            <p className="pt-1 text-[11px] text-[var(--ink-muted)]">
              Alerts at 9 AM on days 10, 5, 2 and 1 before, then at the deadline. Done stops future alerts.
            </p>
          </div>
        ) : null}

        <div className="flex items-center justify-end gap-2 pt-1">
          <GlassButton variant="ghost" disabled={busy} onClick={onClose}>
            Cancel
          </GlassButton>
          <GlassButton variant="primary" disabled={parsedCount === 0 || busy} onClick={onSave}>
            Save {parsedCount}
          </GlassButton>
        </div>
      </div>
    </div>
  );
}
