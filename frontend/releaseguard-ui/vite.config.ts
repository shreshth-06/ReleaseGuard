import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

const core = 'http://localhost:8080';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 3000,
    strictPort: true,
    proxy: {
      '/api': core,
      '/health/core': { target: core, rewrite: () => '/actuator/health/readiness' },
    },
  },
  test: { environment: 'jsdom' },
});
