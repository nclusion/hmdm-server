import { defineConfig, devices } from '@playwright/test';

// The config reads no required variable, so `playwright test --list` works
// with none set. global-setup.ts stops a real run when one is missing.
export default defineConfig({
  testDir: '.',
  globalSetup: './global-setup.ts',
  workers: 1,
  fullyParallel: false,
  retries: 0,
  timeout: 30_000,
  expect: { timeout: 10_000 },
  globalTimeout: 240_000,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: {
    baseURL: process.env.E2E_BASE_URL,
    // Tests that type a credential or use the admin session turn traces off.
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  projects: [
    {
      name: 'admin',
      testMatch: 'admin.spec.ts',
      use: { ...devices['Desktop Chrome'] },
    },
    {
      name: 'device',
      testMatch: 'device.spec.ts',
      dependencies: ['admin'],
      use: { ...devices['Desktop Chrome'] },
    },
  ],
});
