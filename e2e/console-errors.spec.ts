import { expect, test, type Page } from '@playwright/test';
import { trackAppConsoleErrors } from './console-errors';
import { startMockServer } from './mock-server';

let baseUrl = '';
let closeServer: () => Promise<void> = async () => {};

test.beforeAll(async () => {
  const server = await startMockServer();
  baseUrl = server.baseUrl;
  closeServer = server.close;
});

test.afterAll(async () => {
  await closeServer();
});

async function errorsFor(page: Page, testCase: string | null): Promise<string[]> {
  const errors = trackAppConsoleErrors(page, baseUrl);
  const path = testCase === null ? baseUrl : `${baseUrl}?case=${testCase}`;
  await page.goto(path);
  await expect(page.locator('#username')).toBeVisible();
  await page.waitForTimeout(300);
  return errors.current();
}

test('an xtra locale 404 does not fail the sign-in console check', async ({ page }) => {
  expect(await errorsFor(page, null)).toEqual([]);
});

test('an xtra locale 404 for any locale does not fail the check', async ({ page }) => {
  expect(await errorsFor(page, 'it')).toEqual([]);
});

test('a missing script 404 still fails the sign-in console check', async ({ page }) => {
  const errors = await errorsFor(page, 'script');
  expect(errors.join('\n')).toContain('/app/missing.js');
});

test('a missing stylesheet 404 still fails the check', async ({ page }) => {
  const errors = await errorsFor(page, 'style');
  expect(errors.join('\n')).toContain('/app/missing.css');
});

test('a /rest/ 404 still fails the check', async ({ page }) => {
  const errors = await errorsFor(page, 'rest');
  expect(errors.join('\n')).toContain('/rest/private/users/current');
});

test('a 500 for an xtra locale file still fails the check', async ({ page }) => {
  const errors = await errorsFor(page, 'locale-500');
  expect(errors.join('\n')).toContain('tr_TR.json');
});

test('any other console error still fails the check', async ({ page }) => {
  const errors = await errorsFor(page, 'other');
  expect(errors.join('\n')).toContain('database is down');
});

test('an unhandled rejection for an xtra locale 404 does not fail the check', async ({ page }) => {
  expect(await errorsFor(page, 'rejection')).toEqual([]);
});

test('an unhandled rejection for a /rest/ 404 still fails the check', async ({ page }) => {
  const errors = await errorsFor(page, 'rejection-rest');
  expect(errors.join('\n')).toContain('/rest/private/users/current');
});

test('an unhandled rejection for an xtra locale 500 still fails the check', async ({ page }) => {
  const errors = await errorsFor(page, 'rejection-500');
  expect(errors.join('\n')).toContain('tr_TR.json');
});
