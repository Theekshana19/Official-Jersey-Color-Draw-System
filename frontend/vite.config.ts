import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import { fileURLToPath, URL } from 'node:url';

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    port: 5173,
    // Exposed on the LAN so the wheel can be opened on a real phone during Phase 1A.
    // Testing 20 segments on a mid-range Android is the point of this prototype.
    host: true,
  },
  test: {
    // jsdom for component tests; service tests do not require a browser API surface.
    environment: 'jsdom',
    include: ['src/**/*.test.ts', 'src/**/*.test.tsx'],
    pool: 'threads',
    fileParallelism: false,
  },
});
