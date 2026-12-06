import React, { useEffect, useMemo, useRef, useState } from 'react';
import { GlassButton, GlassCard } from '../components/GlassPrimitives.jsx';
import { VolumeIcon } from '../components/Icons.jsx';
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
    <div className="tab-enter mx-auto flex w-full max-w-[680px] flex-col gap-3 px-4 pb-4 pt-2">
      {messages.length === 0 ? (
        <GlassCard className="space-y-3">
          <h2 className="text-xl font-semibold text-[var(--ink)]">How can I help?</h2>
          <p className="text-sm leading-relaxed text-[var(--ink-soft)]">
            Ask a question, set a daily or one-time reminder, or attach a datesheet — 100% private on this phone.
          </p>
          <div className="flex flex-wrap gap-2 pt-1">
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
        </GlassCard>
      ) : null}

      <div className="space-y-3">
        {messages.map((msg, idx) => {
          const isMine = msg.kind === 'You';
          if (isMine) {
            return (
              <div key={msg.id} className="flex justify-end">
                <div className="glass-surface glass-surface-selected max-w-[85%] rounded-[24px] rounded-br-[8px] px-4 py-3">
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
              <div className="glass-surface max-w-[84%] flex-1 rounded-[24px] rounded-tl-[8px] px-4 py-3">
                <div className="mb-1 text-[11px] font-bold uppercase tracking-wide text-[var(--rose)]">
                  Task AI
                </div>
                <ReplyReveal text={msg.text} animate={isFreshReply} reducedMotion={reducedMotion} />
                <div className="mt-2 flex flex-wrap gap-1.5">
                  <GlassButton
                    variant="ghost"
                    className="min-h-10 px-3 py-1 text-xs"
                    onClick={() => onReadAloudToggle(msg.id)}
                  >
                    <VolumeIcon size={14} />
                    <span>{isReading ? 'Stop' : 'Read aloud'}</span>
                  </GlassButton>
                  <GlassButton
                    variant="ghost"
                    className="min-h-10 px-3 py-1 text-xs"
                    onClick={() => onRememberMessage(msg.text)}
                  >
                    <span>Remember</span>
                  </GlassButton>
                </div>
              </div>
            </div>
          );
        })}

        {pendingThinking ? (
          <div className="inline-flex items-center gap-2.5 self-start rounded-full glass-surface px-4 py-2">
            <ThinkingOrb
              size={34}
              style="Listening"
              animated
              night={Boolean(state.night)}
              reducedMotion={reducedMotion}
            />
            <span className="text-sm font-medium text-[var(--ink)]">Thinking…</span>
          </div>
        ) : null}
      </div>

      <div ref={bottomRef} />
    </div>
  );
}
