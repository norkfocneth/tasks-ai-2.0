export function formatTimestamp(millis) {
  if (!millis || Number.isNaN(Number(millis))) return '';
  try {
    const d = new Date(Number(millis));
    const datePart = d.toLocaleDateString('en-IN', {
      weekday: 'short',
      day: 'numeric',
      month: 'short',
    });
    const timePart = d.toLocaleTimeString('en-IN', {
      hour: 'numeric',
      minute: '2-digit',
      hour12: true,
    });
    return `${datePart} · ${timePart}`;
  } catch {
    return String(millis);
  }
}

export function formatWallClock(millis) {
  if (!millis || Number.isNaN(Number(millis))) return '';
  try {
    return new Date(Number(millis)).toLocaleTimeString('en-IN', {
      hour: 'numeric',
      minute: '2-digit',
      hour12: true,
    });
  } catch {
    return '';
  }
}

export function formatHeaderDate(now = new Date()) {
  try {
    return now.toLocaleDateString('en-IN', {
      weekday: 'short',
      day: 'numeric',
      month: 'short',
    });
  } catch {
    return '';
  }
}

export function getGreeting(hour = new Date().getHours()) {
  if (hour >= 5 && hour <= 11) return 'Good morning';
  if (hour >= 12 && hour <= 17) return 'Good afternoon';
  return 'Good evening';
}

export function isSameLocalDay(aMillis, bDate = new Date()) {
  if (!aMillis) return false;
  const a = new Date(Number(aMillis));
  return (
    a.getFullYear() === bDate.getFullYear() &&
    a.getMonth() === bDate.getMonth() &&
    a.getDate() === bDate.getDate()
  );
}

/**
 * Computes the next future local epoch millis (> nowMs) for a wall-clock `HH:mm` string.
 * If that wall-clock time has already passed today (or equals now), rolls forward by 1 day.
 */
export function computeNextDailyWallClockMillis(hhmm, nowMs = Date.now()) {
  const match = /^(\d{1,2}):(\d{2})$/.exec(String(hhmm || '').trim());
  if (!match) return null;
  const hour = Number(match[1]);
  const minute = Number(match[2]);
  if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return null;

  const candidate = new Date(nowMs);
  candidate.setSeconds(0, 0);
  candidate.setHours(hour, minute, 0, 0);
  if (candidate.getTime() <= nowMs) {
    candidate.setDate(candidate.getDate() + 1);
  }
  return candidate.getTime();
}

export function toLocalDateInputValue(millis = Date.now()) {
  const d = new Date(Number(millis));
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, '0');
  const day = String(d.getDate()).padStart(2, '0');
  return `${y}-${m}-${day}`;
}

export function toLocalTimeInputValue(millis = Date.now()) {
  const d = new Date(Number(millis));
  const h = String(d.getHours()).padStart(2, '0');
  const m = String(d.getMinutes()).padStart(2, '0');
  return `${h}:${m}`;
}

export function parseLocalDateTimeInputs(dateStr, timeStr) {
  const dm = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(dateStr || '').trim());
  const tm = /^(\d{1,2}):(\d{2})$/.exec(String(timeStr || '').trim());
  if (!dm || !tm) return null;
  const d = new Date(
    Number(dm[1]),
    Number(dm[2]) - 1,
    Number(dm[3]),
    Number(tm[1]),
    Number(tm[2]),
    0,
    0,
  );
  const ms = d.getTime();
  return Number.isNaN(ms) ? null : ms;
}
