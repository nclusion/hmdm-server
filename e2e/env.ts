// The one place that decides whether an e2e variable is missing.
// A variable is missing when it is unset or holds only white space.
// Messages name a variable, never its value.

export const E2E_VARS = ['E2E_BASE_URL', 'E2E_ADMIN_LOGIN', 'E2E_ADMIN_PASSWORD', 'E2E_DEVICE_NUMBER'] as const;

// check 1 writes the admin session here; device.spec.ts reads it.
// The directory is in .gitignore and is never uploaded.
export const ADMIN_STATE = '.auth/admin.json';

export function missingVars(env: NodeJS.ProcessEnv): string[] {
  return E2E_VARS.filter((name) => {
    const value = env[name];
    return value === undefined || value.trim() === '';
  });
}

export function missingVarsMessage(missing: string[]): string {
  return `E2E: missing environment variables: ${missing.join(', ')}. See e2e/README.md.`;
}

export function e2eEnv(): { baseUrl: string; login: string; password: string; deviceNumber: string } {
  const missing = missingVars(process.env);
  if (missing.length > 0) {
    throw new Error(missingVarsMessage(missing));
  }
  return {
    baseUrl: process.env.E2E_BASE_URL as string,
    login: process.env.E2E_ADMIN_LOGIN as string,
    password: process.env.E2E_ADMIN_PASSWORD as string,
    deviceNumber: process.env.E2E_DEVICE_NUMBER as string,
  };
}
