import { defineConfig } from 'vitest/config'
import path from 'node:path'

// Production security rules (../firestore.rules) against the Firestore emulator. Needs the
// emulator (scripts/test-env-up.sh); runs separately from the unit suite: `npm run test:rules`.
export default defineConfig({
  resolve: { alias: { '@': path.resolve(__dirname, 'src') } },
  test: {
    include: ['rules/**/*.test.ts'],
    environment: 'node',
    fileParallelism: false,
  },
})
