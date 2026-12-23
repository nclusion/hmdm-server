# E2E checks

A small Playwright suite that runs against a deployed HMDM environment. It
checks the basic activities that each deploy must keep working. It is its own
Node project; the Maven build does not read it.

## The checks

| # | Check | How |
|---|---|---|
| 5 | The sign-in page loads with no console error | Browser: open the sign-in page. The form shows. A 404 for an optional xtra locale file is ignored. Any other console error from the app fails the check. |
| 1 | An admin signs in | Browser: sign in as the e2e admin. The device list page shows. |
| 2 | The admin finds the e2e test device | API, with the admin session: an exact device-number search finds the device. |
| 3 | The test device gets its configuration | API: `GET rest/public/sync/configuration/<number>` answers OK with an applications list. |
| 4 | The test device sends its info | API: `POST rest/public/sync/info` with a unique `custom1` marker. The admin search then shows the marker and a newer last-update time. |

The checks run in this order, one at a time, with no retries. The device
checks (3 and 4) do not run until check 2 finds the device. This order is
important: the server makes a new device when a device API call names a
number that it does not know.

The suite writes only to the e2e test device: check 4 replaces its stored
device info and its `custom1` value.

## Variables

| Variable | Value |
|---|---|
| `E2E_BASE_URL` | The base URL of the HMDM web app, with a trailing `/` |
| `E2E_ADMIN_LOGIN` | The e2e admin user name |
| `E2E_ADMIN_PASSWORD` | The e2e admin password |
| `E2E_DEVICE_NUMBER` | The number of the e2e test device |

A variable that is unset or empty counts as missing. When one is missing, the
suite stops before a browser starts and names each missing variable. Messages
name a variable, never its value.

## Run it

```sh
cd e2e
npm ci
npx playwright install chromium
npx playwright test
```

`npx playwright test --list` and `npm run typecheck` need no variables.

The HTML report goes to `playwright-report/`. It holds no credential, but its
request steps show the base URL and the device number. Treat it as private.

Traces are off for the whole suite, because a trace would hold the typed
password and the session cookie. The credentials are not typed with `fill`,
because a fill step title holds the typed value and the report keeps it.
Screenshots are off, because a failure screenshot of the sign-in page shows the
admin login. The admin session goes to `.auth/`,
which is never committed or uploaded.

## Setup

Do this one time in each environment that the suite runs against:

1. Make a device group that holds only the e2e test device.
2. Make the e2e test device in that group, in a configuration that no real
   device uses. Give it a number with a prefix that no real device uses.
3. Make an admin user that can read the device list. Turn "all devices
   available" off and give the user access to the e2e device group only (or
   turn "all devices available" on). Turn two-factor sign-in off for this
   user.

When check 2 fails, the device is missing, or the e2e user cannot see it: the
device search returns only the devices in the groups that the user can access.
