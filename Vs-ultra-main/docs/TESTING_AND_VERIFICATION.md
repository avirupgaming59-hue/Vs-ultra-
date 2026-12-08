# Testing & Verification Strategy

## Automated Unit Tests (`tests/*.test.ts`)
Executed via `npx --yes tsx --test tests/*.test.ts`:
- `diffEngine.test.ts`: Unified & side-by-side line diff accuracy and counters.
- `promptVariables.test.ts`: `{{variable}}` extraction, deduplication, substitution, and missing-variable checks.
- `bridgeProtocol.test.ts`: Protocol version validation, payload size bounds, action sanitization, and trusted origin checks.
- `ansiParser.test.ts`: SGR color/bold/dim/reset parsing and escape stripping.
- `safetyAndDiagnosis.test.ts`: AI & user command safety classification, token redaction, and 20-category error diagnostics.

## Build & Static Typecheck
- `npm run lint` (`tsc --noEmit`)
- `npm run build` (`vite build`)

## Live Browser E2E Verification
Verified against running Express + Vite server on `http://127.0.0.1:3000` using Playwright headless Chromium (`playwright-cli`), checking console errors, failed network requests, interactive UI flows, desktop (`1280x800`) and mobile (`390x844`) responsive screenshots, and reload persistence.

## Known Environment Blockers
- **Android APK / Gradle**: `ANDROID_HOME` is unset and no Android SDK or Gradle workspace exists on disk in this web-rewritten container.
- **GitHub Remote OAuth / Push**: No `.git` origin remote or GitHub OAuth token is provisioned in the container.
