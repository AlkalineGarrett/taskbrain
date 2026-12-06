import { defineConfig } from 'vite'
import { defaultExclude } from 'vitest/config'
import react from '@vitejs/plugin-react'
import path from 'path'

export default defineConfig({
  plugins: [react()],
  server: {
    // Reachable on the home LAN as http://taskbrain.home (Caddy reverse-proxies :80 -> :5173).
    // See ~/workspace/quinta-networking/home-lan-servers.md. Two things are needed:
    //   host: bind IPv4 loopback. Vite's default 'localhost' resolves to ::1 first on macOS and
    //     binds IPv6-only, but Caddy dials 127.0.0.1 — the mismatch gives a 502. Pin to 127.0.0.1.
    //   allowedHosts: Vite otherwise rejects a non-localhost Host ("Invalid Host header").
    //   port + strictPort: Caddy proxies to 5173 only; fail loudly instead of drifting to 5174.
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    allowedHosts: ['taskbrain.home'],
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, 'src'),
    },
  },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: ['./src/__tests__/setup.ts'],
    // Vitest's default glob would otherwise import web/e2e/*.spec.ts and
    // crash at top-level test.describe() from @playwright/test, producing
    // 11 phantom file failures. Run the e2e suite via `npm run test:e2e`.
    // rules/ needs the Firestore emulator: `npm run test:rules`.
    exclude: [...defaultExclude, '**/e2e/**', 'rules/**'],
    coverage: {
      include: ['src/**/*.{ts,tsx}'],
      exclude: ['src/__tests__/**', 'src/main.tsx', 'src/vite-env.d.ts'],
    },
  },
})
