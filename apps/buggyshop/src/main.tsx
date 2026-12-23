import { createRoot } from 'react-dom/client';
import { BrowserRouter } from 'react-router';
import { App } from './App.tsx';
import { api, type Start } from './api.ts';
import './styles.css';

// Shreshth :: No StrictMode: it repeats requests in development, which would shift the BUG-08 pattern.
const root = createRoot(document.getElementById('root')!);
api<Start>('GET', '/api/start').then(
  (start) =>
    root.render(
      <BrowserRouter>
        <App start={start} />
      </BrowserRouter>,
    ),
  () => root.render(<p role="alert">BuggyShop could not be reached. Reload the page to try again.</p>),
);
