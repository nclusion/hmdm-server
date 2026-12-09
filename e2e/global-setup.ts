import { missingVarsMessage, missingVars } from './env';

// Stops the run before a browser starts when a variable is unset or empty.
export default function globalSetup(): void {
  const missing = missingVars(process.env);
  if (missing.length > 0) {
    throw new Error(missingVarsMessage(missing));
  }
}
