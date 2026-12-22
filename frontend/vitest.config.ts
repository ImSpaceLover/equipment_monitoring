import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    include: ['src/**/*.test.{ts,tsx}'],
    css: false,
    // model time is always Moscow; the browser zone must not change labels (TIME-01)
    env: { TZ: 'America/New_York' },
  },
});
