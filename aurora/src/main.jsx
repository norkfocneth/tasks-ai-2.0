import React from 'react';
import { createRoot } from 'react-dom/client';
import App from './App.jsx';
import { setupTaskAiReceiver } from './bridge/nativeBridge.js';

setupTaskAiReceiver();

const rootEl = document.getElementById('root');
if (rootEl) {
  createRoot(rootEl).render(<App />);
}
