import { defineConfig, devices } from '@playwright/test';

// These tests talk to the local mock server only. They do not read the
// deployed-environment variables, so they do not use global-setup.ts.
export default defineConfig({
  testMatch: 'console-errors.spec.ts',
  workers: 1,
  fullyParallel: false,
  retries: 0,
  timeout: 15_000,
  reporter: 'list',
  use: {
    ...devices['Desktop Chrome'],
    trace: 'off',
    screenshot: 'off',
  },
});
