import React, { useEffect, useMemo, useRef, useState } from 'react';
import { GlassButton, GlassCard } from '../components/GlassPrimitives.jsx';
import { PlusIcon, VolumeIcon } from '../components/Icons.jsx';
import ThinkingOrb from '../components/ThinkingOrb.jsx';

const STARTERS = [
  { label: 'Set a reminder', text: 'Remind me today at ' },
  { label: 'Plan a study session', text: 'Help me plan my study session for ' },
  { label: 'Roz 2 pm medicine', text: 'Roz 2 pm medicine' },
  { label: 'Kal 7 am DBMS exam', text: 'Kal subah 7 baje mera DBMS exam hai in Room 204' },
];

function ReplyReveal({ text, animate, reducedMotion }) {
  const words = useMemo(() => String(text || '').split(/(\s+)/), [text]);
  const [visibleCount, setVisibleCount] = useState(animate && !reducedMotion ? 1 : words.length);

  useEffect(() => {
    if (!animate || reducedMotion) {
      setVisibleCount(words.length);
      return undefined;
    }
    setVisibleCount(1);
    const stepMs = Math.max(14, Math.min(34, Math.floor(1400 / Math.max(1, words.length))));
    const timer = setInterval(() => {
      setVisibleCount(prev => {
        if (prev >= words.length) {
          clearInterval(timer);
          return words.length;
        }
        return prev + 2;
      });
    }, stepMs);
    return () => clearInterval(timer);
  }, [text, animate, reducedMotion, words.length]);

  if (!animate || reducedMotion || visibleCount >= words.length) {
    return <p className="whitespace-pre-wrap text-sm leading-relaxed text-[var(--ink)]">{text}</p>;
  }
  return (
    <p className="whitespace-pre-wrap text-sm leading-relaxed text-[var(--ink)]">
      {words.slice(0, visibleCount).join('')}
      <span className="opacity-0">{words.slice(visibleCount).join('')}</span>
    </p>
  );
}

export default function ChatScreen({
  state,
  reducedMotion,
  onEnterChat,
  onStarter,
  onReadAloudToggle,
  onRememberMessage,
}) {
  const bottomRef = useRef(null);

  useEffect(() => {
    onEnterChat?.();
  }, [onEnterChat]);

  const entries = Array.isArray(state.entries) ? state.entries : [];
  const outgoing = state.outgoingPrompt;
  const messages = useMemo(() => {
    const history = entries.filter(e => e.kind === 'You' || e.kind === 'Assistant');
    if (outgoing && !history.some(m => m.id === outgoing.savedId)) {
      return [...history, { id: outgoing.id, kind: 'You', text: outgoing.text }];
    }
    return history;
  }, [entries, outgoing]);

  const lastPromptIdx = useMemo(() => {
    for (let i = messages.length - 1; i >= 0; i--) {
      if (messages[i].kind === 'You') return i;
    }
    return -1;
  }, [messages]);
  const lastPromptId = lastPromptIdx >= 0 ? messages[lastPromptIdx].id : null;
  const pendingThinking = Boolean(state.busy);

  useEffect(() => {
    if (bottomRef.current && typeof bottomRef.current.scrollIntoView === 'function') {
      bottomRef.current.scrollIntoView({ behavior: reducedMotion ? 'auto' : 'smooth', block: 'end' });
    }
  }, [messages.length, pendingThinking, reducedMotion]);

  return (
    <div className="tab-enter mx-auto flex w-full max-w-[680px] flex-col gap-3.5 px-4 pb-4 pt-2">
      {messages.length === 0 ? (
        <div className="flex flex-col items-center">
          <GlassCard className="relative w-full space-y-2.5 rounded-[28px] px-5 py-4 text-center">
            <h2 className="text-xl font-semibold tracking-tight text-[var(--ink)]">How can I help?</h2>
            <p className="mx-auto max-w-[44ch] text-xs leading-relaxed text-[var(--ink-soft)]">
              Ask a question, set a daily or one-time reminder, or attach a datesheet — 100% private on this phone.
            </p>
            <span
              aria-hidden="true"
              className="absolute -bottom-1.5 left-1/2 h-3 w-3 -translate-x-1/2 rounded-full border-2 border-[var(--glass-border)] bg-[var(--ink)]/70 shadow-xs"
            />
          </GlassCard>

          {/* Curved Hairline Node Connector Hub matching reference video */}
          <div className="relative flex w-full flex-col items-center" aria-hidden="true">
            <div className="h-6 w-px bg-[var(--ink-muted)]/35" />
            <div className="glass-surface flex h-10 w-10 items-center justify-center rounded-full text-[var(--ink-soft)]">
              <PlusIcon size={16} />
            </div>
            <svg viewBox="0 0 280 24" className="h-5 w-64 text-[var(--ink-muted)]/35">
              <path d="M 140 0 C 140 14, 48 8, 48 24" fill="none" stroke="currentColor" strokeWidth="1.2" />
              <path d="M 140 0 C 140 14, 232 8, 232 24" fill="none" stroke="currentColor" strokeWidth="1.2" />
            </svg>
          </div>

          <div className="flex w-full flex-wrap items-center justify-center gap-2">
            {STARTERS.map(s => (
              <GlassButton
                key={s.label}
                variant="secondary"
                className="min-h-10 rounded-full px-3.5 py-1.5 text-xs"
                onClick={() => onStarter(s.text)}
              >
                {s.label}
              </GlassButton>
            ))}
          </div>
        </div>
      ) : null}

      <div className="space-y-3">
        {messages.map((msg, idx) => {
          const isMine = msg.kind === 'You';
          if (isMine) {
            return (
              <div key={msg.id} className="flex justify-end">
                <div className="glass-surface glass-surface-selected max-w-[85%] rounded-[26px] rounded-br-[8px] px-4 py-3">
                  <div className="mb-0.5 text-[11px] font-semibold uppercase tracking-wide text-[var(--accent)]">
                    You
                  </div>
                  <p className="whitespace-pre-wrap text-sm leading-relaxed text-[var(--ink)]">{msg.text}</p>
                </div>
              </div>
            );
          }

          const isFreshReply =
            state.latestSentPromptId != null &&
            state.latestSentPromptId === lastPromptId &&
            idx === lastPromptIdx + 1;
          const isReading = state.readingMessageId === msg.id;

          return (
            <div key={msg.id} className="flex items-start gap-2.5">
              <div className="pt-1">
                <ThinkingOrb
                  size={36}
                  style="Listening"
                  animated={idx === messages.length - 1}
                  night={Boolean(state.night)}
                  reducedMotion={reducedMotion}
                />
              </div>
              <div className="glass-surface max-w-[84%] flex-1 rounded-[26px] rounded-tl-[8px] px-4 py-3">
                <div className="mb-1 text-[11px] font-bold uppercase tracking-wide text-[var(--rose)]">
                  Task AI
                </div>
                <ReplyReveal text={msg.text} animate={isFreshReply} reducedMotion={reducedMotion} />
                <div className="mt-2 flex flex-wrap gap-1.5">
                  <GlassButton
                    variant="ghost"
                    className="min-h-10 rounded-full px-3 py-1 text-xs"
                    onClick={() => onReadAloudToggle(msg.id)}
                  >
                    <VolumeIcon size={14} />
                    <span>{isReading ? 'Stop' : 'Read aloud'}</span>
                  </GlassButton>
                  <GlassButton
                    variant="ghost"
                    className="min-h-10 rounded-full px-3 py-1 text-xs"
                    onClick={() => onRememberMessage(msg.text)}
                  >
                    <span>Remember</span>
                  </GlassButton>
                </div>
              </div>
            </div>
          );
        })}

        {/* Signature Scanning Reticle Thinking Frame matching reference video */}
        {pendingThinking ? (
          <div className="flex justify-center py-3">
            <div className="glass-surface relative flex w-full max-w-[260px] flex-col items-center justify-center rounded-[26px] px-6 py-6">
              <span className="glass-reticle-corner left-3 top-3 rounded-tl-lg border-l-2 border-t-2" aria-hidden="true" />
              <span className="glass-reticle-corner right-3 top-3 rounded-tr-lg border-r-2 border-t-2" aria-hidden="true" />
              <span className="glass-reticle-corner bottom-3 left-3 rounded-bl-lg border-b-2 border-l-2" aria-hidden="true" />
              <span className="glass-reticle-corner bottom-3 right-3 rounded-br-lg border-b-2 border-r-2" aria-hidden="true" />
              <ThinkingOrb
                size={68}
                style="Listening"
                animated
                night={Boolean(state.night)}
                reducedMotion={reducedMotion}
              />
              <span className="mt-2.5 text-xs font-medium tracking-wide text-[var(--ink-soft)]">
                Thinking…
              </span>
            </div>
          </div>
        ) : null}
      </div>

      <div ref={bottomRef} />
    </div>
  );
}
