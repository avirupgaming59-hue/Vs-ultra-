# WebView & Browser Security Architecture

## Trust Boundaries
1. **No Unrestricted `file://` Access**: Filesystem reads and writes pass through `resolveSafePath()` in `server/workspaceRuntime.ts`, canonicalizing paths and rejecting traversal attempts (`..`) outside the workspace directory.
2. **Origin Validation & Rate Limiting**: `/api/bridge` checks `isTrustedBridgeOrigin(origin, host)` (`127.0.0.1`, `localhost`, or matching host header) and enforces a sliding-window rate limit (120 requests / 10 seconds per IP).
3. **Sandboxed Extensions**: Extension cards mount with `sandbox="allow-scripts"` without `allow-same-origin` or `allow-top-navigation`.
4. **No Client-Side API Secrets**: `GEMINI_API_KEY` stays strictly server-side (`server.ts`). Terminal and diagnostic outputs pass through `redactSensitiveText()` (`server/safety.ts`) before reaching UI logs.
5. **PIN Lock & Privacy Shield**: Optional 4–12 digit App PIN uses Web Crypto PBKDF2-SHA256 (`100,000` iterations) via `src/utils/secureVault.ts`, plus focus-blur Privacy Shield masking.
