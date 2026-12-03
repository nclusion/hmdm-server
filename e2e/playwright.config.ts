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
    // Off for the whole suite. A trace records typed values, request bodies
    // and cookies, and GitHub does not mask secrets in an artifact. Playwright
    // sets trace per worker, not per test, so one file cannot turn it on for
    // check 5 alone.
    trace: 'off',
    // Off: a failure screenshot of the sign-in page shows the admin login.
    // Only the admin checks use a page.
    screenshot: 'off',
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
