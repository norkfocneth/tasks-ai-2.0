import { useEffect, useState } from 'react';
import { createRoot } from 'react-dom/client';
import Aurora from './components/Aurora';

const params = new URLSearchParams(location.search);
const systemReduced = matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
const initialNight = params.get('night') === '1';
const initialStill = params.get('still') === '1' || systemReduced;

const GEMINI_DAY_STOPS = ['#38BDF8', '#4285F4', '#8B5CF6', '#EC799A', '#4FD1E8'];
const GEMINI_NIGHT_STOPS = ['#1E88E5', '#4285F4', '#7E57C2', '#D96570', '#3CD3DC'];

function GeminiAuroraApp() {
  const [state, setState] = useState({ night: initialNight, still: initialStill });

  useEffect(() => {
    window.__setAuroraState = next => {
      if (!next || typeof next !== 'object') return;
      setState(prev => ({
        night: typeof next.night === 'boolean' ? next.night : prev.night,
        still: typeof next.still === 'boolean' ? next.still || systemReduced : prev.still,
      }));
    };
    return () => {
      delete window.__setAuroraState;
    };
  }, []);

  const { night, still } = state;
  return (
    <div className="aurora-stage">
      <Aurora
        colorStops={night ? GEMINI_NIGHT_STOPS : GEMINI_DAY_STOPS}
        amplitude={night ? 1.15 : 1.05}
        blend={night ? 0.72 : 0.78}
        height={night ? 0.54 : 0.50}
        scale={night ? 0.95 : 0.90}
        glow={night ? 0.85 : 0.75}
        brightness={night ? 1.08 : 0.92}
        layers={night ? 3 : 2}
        speed={0.55}
        opacity={night ? 0.96 : 0.68}
        lightMode={!night}
        mouseInteraction={false}
        intro={!still}
        paused={still}
      />
    </div>
  );
}

createRoot(document.getElementById('root')).render(<GeminiAuroraApp />);
