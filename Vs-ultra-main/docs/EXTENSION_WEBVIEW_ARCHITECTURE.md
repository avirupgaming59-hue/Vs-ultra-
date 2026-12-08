# Extension WebView Architecture

## Sandboxed Plugin Host (`src/components/WorkbenchToolsModal.tsx`)
- **Catalog & Permissions**: Built-in extension manifests declare explicit permissions (`preview.readTelemetry`, `ui.panel`, `workspace.readOnly`) and persistent enable/disable toggles stored in `localStorage`.
- **Iframe Isolation**: Enabled extensions mount inside `<iframe sandbox="allow-scripts">` using static `srcDoc` bundles, ensuring extension scripts cannot access `localStorage`, session PINs, cookies, or parent DOM nodes.
- **Event Bridge**: Extensions communicate back to the Workbench Extension Log via structured `postMessage({ source: 'vsshell-extension', extId, event, ts })` events.
