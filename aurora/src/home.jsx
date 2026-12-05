import { useEffect, useState } from 'react';
import { createRoot } from 'react-dom/client';
import Aurora from './components/Aurora';

const params = new URLSearchParams(location.search);
const systemReduced = matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
const initialNight = params.get('night') === '1';
const initialStill = params.get('still') === '1' || systemReduced;
const initialQuiet = params.get('quiet') === '1';

const GEMINI_DAY_STOPS = ['#38BDF8', '#4285F4', '#8B5CF6', '#EC799A', '#4FD1E8'];
const GEMINI_NIGHT_STOPS = ['#1E88E5', '#4285F4', '#7E57C2', '#D96570', '#3CD3DC'];

function GeminiAuroraApp() {
  const [state, setState] = useState({
    night: initialNight,
    still: initialStill,
    quiet: initialQuiet,
  });

  useEffect(() => {
    window.__setAuroraState = next => {
      if (!next || typeof next !== 'object') return;
      setState(prev => ({
        night: typeof next.night === 'boolean' ? next.night : prev.night,
        still: typeof next.still === 'boolean' ? next.still || systemReduced : prev.still,
        quiet: typeof next.quiet === 'boolean' ? next.quiet : prev.quiet,
      }));
    };
    return () => {
      delete window.__setAuroraState;
    };
  }, []);

  const { night, still, quiet } = state;
  const opacity = night ? (quiet ? 0.78 : 0.96) : (quiet ? 0.48 : 0.70);
  const height = night ? (quiet ? 0.48 : 0.54) : (quiet ? 0.44 : 0.50);
  const glow = night ? (quiet ? 0.72 : 0.86) : (quiet ? 0.62 : 0.76);
  const speed = quiet ? 0.42 : 0.55;

  return (
    <div className="aurora-stage">
      <Aurora
        colorStops={night ? GEMINI_NIGHT_STOPS : GEMINI_DAY_STOPS}
        amplitude={night ? 1.15 : 1.05}
        blend={night ? 0.72 : 0.78}
        height={height}
        scale={night ? 0.95 : 0.90}
        glow={glow}
        brightness={night ? 1.06 : 0.92}
        layers={night ? 3 : 2}
        speed={speed}
        opacity={opacity}
        lightMode={!night}
        mouseInteraction={false}
        intro={!still}
        paused={still}
      />
    </div>
  );
}

createRoot(document.getElementById('root')).render(<GeminiAuroraApp />);
