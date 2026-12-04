import path from 'node:path';
import { expect, request, test, type Locator } from '@playwright/test';
import { ADMIN_STATE, e2eEnv } from './env';
import { DEVICE_NOT_FOUND, findDevice } from './hmdm-api';

const adminState = path.resolve(__dirname, ADMIN_STATE);

// Types a credential without a `fill` step. Playwright titles a fill step with
// the typed value, and the HTML report keeps every step title, also with
// traces off. An evaluate step title does not hold its argument. The input
// event updates the AngularJS model.
async function setSecret(field: Locator, value: string): Promise<void> {
  await field.evaluate((element, text) => {
    const input = element as HTMLInputElement;
    input.value = text;
    input.dispatchEvent(new Event('input', { bubbles: true }));
  }, value);
}

// A failed sign-in keeps the password in the field. Playwright's error
// snapshot then stores that field value in test-results, and the HTML
// report attaches the snapshot. Clear it before any assertion can fail.
async function clearSecret(field: Locator): Promise<void> {
  await field.evaluate((element) => {
    const input = element as HTMLInputElement;
    input.value = '';
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

test.describe.serial('admin', () => {
  test('check 5: the sign-in page loads with no console error', async ({ page }) => {
    const { baseUrl } = e2eEnv();
    const errors: string[] = [];
    page.on('console', (message) => {
      if (message.type() === 'error' && message.location().url.startsWith(baseUrl)) {
        errors.push(`console: ${message.text()}`);
      }
    });
    page.on('pageerror', (error) => {
      // An uncaught error has no source URL of its own. Keep it when its
      // stack names one of the app's scripts, or when the stack names none.
      const stack = error.stack ?? '';
      if (stack.includes(baseUrl) || !/https?:\/\//.test(stack)) {
        errors.push(`pageerror: ${error.message}`);
      }
    });

    await page.goto('./');

    await expect(page.locator('#username')).toBeVisible();
    await expect(page.locator('#password')).toBeVisible();
    await expect(page.locator('button[type=submit]')).toBeVisible();
    expect(errors, 'console errors from the app').toEqual([]);
  });

  test('check 1: an admin signs in', async ({ page }) => {
    const { login, password } = e2eEnv();
    await page.goto('./');
    await setSecret(page.locator('#username'), login);
    await setSecret(page.locator('#password'), password);
    // The page hashes or encrypts the password before it sends it, so this
    // works with and without the server's transmitPassword setting.
    // onLogin reads the model before this click returns.
    try {
      await page.locator('button[type=submit]').click();
    } finally {
      await clearSecret(page.locator('#password'));
    }

    await expect(page).not.toHaveURL(/#\/login/);
    await expect(page.locator('[ng-controller="DevicesTabController"]')).toBeVisible();
    await expect(page.locator('.panel-danger .panel-heading')).toHaveCount(0);

    await page.context().storageState({ path: adminState });
  });

  test('check 2: the admin finds the e2e test device', async () => {
    // Each test gets a new page, so this one loads the session that check 1
    // saved.
    const { baseUrl, deviceNumber } = e2eEnv();
    const api = await request.newContext({ baseURL: baseUrl, storageState: adminState });
    try {
      const device = await findDevice(api, deviceNumber);
      expect(device, DEVICE_NOT_FOUND).toBeDefined();
    } finally {
      await api.dispose();
    }
  });
});
