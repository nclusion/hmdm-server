import path from 'node:path';
import { expect, request, test } from '@playwright/test';
import { ADMIN_STATE, e2eEnv } from './env';
import { DEVICE_NOT_FOUND, findDevice, getConfiguration, sendInfo } from './hmdm-api';

const adminState = path.resolve(__dirname, ADMIN_STATE);

// The admin session from check 1. Traces are off for the suite in
// playwright.config.ts, because a trace would hold this session cookie.
test.use({ storageState: adminState });

test.describe.serial('device', () => {
  // The `device` project depends on `admin`, so it does not run when check 2
  // fails. This guard covers a run with --no-deps: no device API call runs
  // until the admin finds the device, because the server makes a new device
  // for an unknown number.
  test.beforeAll(async () => {
    const { baseUrl, deviceNumber } = e2eEnv();
    const api = await request.newContext({ baseURL: baseUrl, storageState: adminState });
    try {
      if ((await findDevice(api, deviceNumber)) === undefined) {
        throw new Error(DEVICE_NOT_FOUND);
      }
    } finally {
      await api.dispose();
    }
  });

  test('check 3: the test device gets its configuration', async ({ request }) => {
    const { deviceNumber } = e2eEnv();
    const body = await getConfiguration(request, deviceNumber);
    expect(body.status).toBe('OK');
    expect(Array.isArray(body.data?.applications), 'the configuration has an applications list').toBe(true);
  });

  test('check 4: the test device sends its info and the admin reads it back', async ({ request }) => {
    const { deviceNumber } = e2eEnv();
    const marker = `e2e-${Date.now()}`;

    const before = await findDevice(request, deviceNumber);
    expect(before, DEVICE_NOT_FOUND).toBeDefined();

    const sent = await sendInfo(request, deviceNumber, marker);
    expect(sent.status).toBe('OK');

    // The server sets lastUpdate from the database clock
    // (DeviceMapper.updateDeviceInfo) and saves custom1 when it is not null.
    const after = await findDevice(request, deviceNumber);
    expect(after, DEVICE_NOT_FOUND).toBeDefined();
    expect(after!.custom1).toBe(marker);
    expect(after!.lastUpdate ?? 0).toBeGreaterThan(before!.lastUpdate ?? 0);
  });
});
