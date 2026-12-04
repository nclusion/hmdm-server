import type { Page } from '@playwright/test';

// Optional static files. A 404 whose path matches one pattern is not a
// sign-in failure. The pattern is the path only, on any host. A 404 for a
// script, a stylesheet or a /rest/ call does not match. Any status other
// than 404, including a 5xx for one of these paths, still fails the check.
export const IGNORED_404_PATHS: readonly RegExp[] = [
  // The xtra plugin requests a JSON file for every locale. A locale with
  // no file of its own answers 404, and the sign-in page still loads.
  /^\/app\/components\/plugins\/xtra\/i18n\/[^/]+\.json$/,
];

// Playwright's ConsoleMessage.location().url is the URL of the resource
// that produced the message (@playwright/test 1.65.2, ConsoleMessage.location).
const STATUS_IN_TEXT = /status of (\d{3})|"status"\s*:\s*(\d{3})|\bstatus\s*[:=]\s*(\d{3})/i;

export function isIgnoredOptional404(path: string, status: number): boolean {
  if (status !== 404) return false;
  return IGNORED_404_PATHS.some((pattern) => pattern.test(path));
}

export function trackAppConsoleErrors(page: Page, baseUrl: string): { current(): string[] } {
  const errors: string[] = [];
  const statusByPath = new Map<string, number>();

  page.on('response', (response) => {
    const path = pathname(response.url());
    if (path !== null) statusByPath.set(path, response.status());
  });

  page.on('console', (message) => {
    if (message.type() !== 'error') return;
    const locationUrl = message.location().url;
    const text = message.text();
    if (ignored404(locationUrl, text, statusByPath)) return;
    if (!locationUrl.startsWith(baseUrl)) return;
    errors.push(`console: ${text} (${locationUrl})`);
  });

  page.on('pageerror', (error) => {
    const stack = error.stack ?? '';
    const text = `${error.message}\n${stack}`;
    if (isIgnored404Text(text)) return;
    if (stack.includes(baseUrl) || !/https?:\/\//.test(stack)) {
      errors.push(`pageerror: ${error.message}`);
    }
  });

  return { current: () => errors };
}

function ignored404(locationUrl: string, text: string, statusByPath: Map<string, number>): boolean {
  const path = pathname(locationUrl);
  const status = (path !== null ? statusByPath.get(path) : undefined) ?? statusIn(text);
  if (path !== null && status !== null && isIgnoredOptional404(path, status)) return true;
  return isIgnored404Text(text);
}

function isIgnored404Text(text: string): boolean {
  const status = statusIn(text);
  if (status !== 404) return false;
  return pathsIn(text).some((path) => isIgnoredOptional404(path, 404));
}

function statusIn(text: string): number | null {
  const match = text.match(STATUS_IN_TEXT);
  if (!match) return null;
  return Number(match[1] ?? match[2] ?? match[3]);
}

function pathsIn(text: string): string[] {
  const found = text.match(/(?:https?:\/\/[^\s"')]+|\/[^\s"')]+|app\/components\/plugins\/xtra\/i18n\/[^\s"')]+)/g) ?? [];
  return found
    .map((item) => pathname(item.startsWith('app/') ? `/${item}` : item))
    .filter((item): item is string => item !== null);
}

function pathname(url: string): string | null {
  try {
    return new URL(url, 'http://local').pathname;
  } catch {
    return null;
  }
}
