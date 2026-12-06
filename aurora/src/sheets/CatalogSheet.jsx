import React, { useMemo, useState } from 'react';
import { DEFAULT_CAPABILITY_CATALOG, scrollFocusedFieldIntoView } from '../bridge/nativeBridge.js';
import { GlassCard } from '../components/GlassPrimitives.jsx';
import { CloseIcon, SearchIcon } from '../components/Icons.jsx';

export default function CatalogSheet({ open, catalog, onClose, onPickExample }) {
  const [query, setQuery] = useState('');

  const categories = Array.isArray(catalog) && catalog.length > 0 ? catalog : DEFAULT_CAPABILITY_CATALOG;
  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return categories;
    return categories
      .map(cat => {
        const examplesEn = (cat.examplesEn || []).filter(ex => ex.toLowerCase().includes(q));
        const examplesHi = (cat.examplesHi || []).filter(ex => ex.toLowerCase().includes(q));
        const headerMatch =
          cat.title.toLowerCase().includes(q) || cat.summary.toLowerCase().includes(q);
        if (headerMatch) return cat;
        if (examplesEn.length > 0 || examplesHi.length > 0) {
          return { ...cat, examplesEn, examplesHi };
        }
        return null;
      })
      .filter(Boolean);
  }, [categories, query]);

  if (!open) return null;

  return (
    <div
      className="fixed inset-0 z-40 flex items-end justify-center bg-black/35 backdrop-blur-xs"
      role="dialog"
      aria-modal="true"
      aria-label="Supported Tasks & Capabilities"
      onClick={onClose}
    >
      <div
        className="glass-sheet sheet-enter modal-scroll-safe max-h-[90vh] w-full max-w-[640px] overflow-y-auto rounded-t-[30px] px-5 pb-6 pt-4"
        onClick={e => e.stopPropagation()}
      >
        <div className="mb-2 flex items-center justify-between gap-2">
          <h2 className="text-xl font-bold text-[var(--ink)]">Supported Tasks & Capabilities</h2>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close capabilities"
            className="pressable inline-flex h-11 w-11 items-center justify-center rounded-full text-[var(--ink-muted)] hover:bg-[var(--accent-soft)]"
          >
            <CloseIcon size={18} />
          </button>
        </div>

        <p className="mb-3 text-xs text-[var(--ink-soft)]">
          Tap any English or Hinglish example to try it directly in Chat.
        </p>

        <div className="relative mb-4">
          <SearchIcon
            size={16}
            className="pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2 text-[var(--ink-muted)]"
          />
          <input
            type="search"
            aria-label="Filter capabilities"
            value={query}
            onFocus={scrollFocusedFieldIntoView}
            onChange={e => setQuery(e.target.value)}
            placeholder="Search daily habits, OCR, alarms, Hinglish…"
            className="glass-input min-h-11 w-full rounded-2xl py-2 pl-10 pr-3.5 text-sm"
          />
        </div>

        <div className="space-y-3">
          {filtered.length === 0 ? (
            <GlassCard>
              <p className="text-sm text-[var(--ink-muted)]">No matching capabilities for "{query}".</p>
            </GlassCard>
          ) : (
            filtered.map(cat => {
              const examples = [...(cat.examplesEn || []), ...(cat.examplesHi || [])];
              return (
                <GlassCard key={cat.id} className="space-y-2">
                  <h3 className="text-sm font-bold text-[var(--accent)]">{cat.title}</h3>
                  <p className="text-xs leading-relaxed text-[var(--ink-soft)]">{cat.summary}</p>
                  <div className="flex flex-wrap gap-1.5 pt-1">
                    {examples.map(example => (
                      <button
                        key={example}
                        type="button"
                        onClick={() => onPickExample(example)}
                        className="pressable rounded-full border border-[var(--glass-border)] bg-[var(--input-bg)] px-3 py-1.5 text-left text-xs font-medium text-[var(--ink)] hover:border-[var(--accent)]"
                      >
                        “{example}”
                      </button>
                    ))}
                  </div>
                </GlassCard>
              );
            })
          )}
        </div>
      </div>
    </div>
  );
}
