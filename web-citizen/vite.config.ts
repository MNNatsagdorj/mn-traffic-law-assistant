import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';

// The citizen site reaches the backend through its own origin: here the dev
// server proxies /api, in production a reverse proxy does (README). The
// answer arrives as server-sent events, which the proxy passes on as they
// come.
const backend = process.env.BACKEND_URL ?? 'http://127.0.0.1:8088';
const server = {
  host: '127.0.0.1',
  port: 5175,
  strictPort: true,
  proxy: { '/api': { target: backend } },
};

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server,
  preview: server,
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    css: false,
  },
});
