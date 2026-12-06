import { defineConfig } from 'vitest/config';

export default defineConfig({
  test: {
    environment: 'node',
    globals: true,
    coverage: {
      provider: 'v8',
      include: ['src/main/configStore.ts', 'src/main/processArgs.ts', 'src/main/processManager.ts'],
      reporter: ['text', 'json-summary'],
    },
  },
});
