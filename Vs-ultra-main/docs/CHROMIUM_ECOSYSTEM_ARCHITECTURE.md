# Chromium Ecosystem Architecture

## Overview
VS Ultra runs a unified React 19 + TypeScript + Vite web application backed by an Express 5 runtime server (`server.ts`). Same-origin workspaces, live web previews, and sandboxed extension hosts execute inside isolated browser contexts (`<iframe>`) backed by localhost HTTP endpoints (`/preview/:slug/*`).

## Rendering & Process Isolation
- **Workspace Preview Context**: Served from same-origin `/preview/:slug/*` and dedicated managed loopback servers (`127.0.0.1:8081+`) with an injected lightweight diagnostic harness capturing `console.*`, runtime errors, and `fetch` latency via `window.parent.postMessage(..., window.location.origin)`.
- **Extension Host Context**: Extensions run inside `<iframe sandbox="allow-scripts">` (`srcDoc`), preventing DOM access to the parent IDE shell or local storage.
- **Responsive Viewport Simulation**: Supports `Fluid`, `Mobile (390px)`, `Tablet (768px)`, and `Desktop (1280px)` frames plus 70%–150% zoom scaling.

## Native WebView Host Readiness
On platforms without an Android SDK (`ANDROID_HOME=unset`), Chromium desktop/mobile browser engines serve the full workspace directly. The `NativeBridgeClient` (`src/bridge/nativeBridge.ts`) detects `window.vsshellBridge` automatically if hosted inside an Android WebView container while falling back seamlessly to `/api/bridge`.
