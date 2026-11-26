import { createRoot } from 'react-dom/client';
import Aurora from './components/Aurora';

const params = new URLSearchParams(location.search);
const still = params.has('still') || matchMedia('(prefers-reduced-motion: reduce)').matches;
createRoot(document.getElementById('root')).render(
  <div style={{ width: '100%', height: '600px', position: 'relative' }}>
    <Aurora
      colorStops={['#ffffff', '#9aa0ad', '#ffffff']}
      amplitude={1}
      blend={0.5}
      height={0.45}
      speed={1}
      glow={0.6}
      brightness={0.8}
      paused={still}
    />
  </div>
);
