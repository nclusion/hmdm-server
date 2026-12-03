import { expect, type APIRequestContext } from '@playwright/test';

export type DeviceRow = {
  id: number;
  number: string;
  configurationId: number;
  lastUpdate: number | null;
  custom1: string | null;
};

export const DEVICE_NOT_FOUND =
  'The e2e admin did not find the e2e test device (E2E_DEVICE_NUMBER). ' +
  'The device is missing, or the e2e user cannot see it. See "Setup" in e2e/README.md.';

// Searches the device list as the signed-in admin. With fastSearch the server
// matches devices.number exactly, or the last digits of the number
// (DeviceMapper.xml, DeviceSearchRequest.getValue), so the exact match below
// picks the e2e device. The search returns only devices that the user can see.
export async function findDevice(request: APIRequestContext, number: string): Promise<DeviceRow | undefined> {
  const response = await request.post('rest/private/devices/search', {
    data: { value: number, fastSearch: true, pageNum: 1, pageSize: 50 },
  });
  expect(response.status(), 'device search HTTP status').toBe(200);
  const body = await response.json();
  expect(body.status, 'device search status').toBe('OK');
  const items: DeviceRow[] = body.data?.devices?.items ?? [];
  return items.find((item) => item.number === number);
}
