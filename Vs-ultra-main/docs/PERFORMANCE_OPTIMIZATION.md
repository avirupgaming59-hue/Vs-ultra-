# Performance Optimization & AMOLED UI

## Measures Implemented
1. **True Black AMOLED Theme (`ThemePreset.PURE_AMOLED`)**: Uses `#000000` canvas and `#06070A` card surfaces (`src/theme/presets.ts`) for minimal OLED power draw and crisp contrast.
2. **Bounded Buffers & Large-File Pagination**: Terminal buffers cap at 300 lines, runtime/devtools logs cap at 150–250 entries, `listWorkspaceFiles()` skips `node_modules`/`.git` and caps initial file payloads at 64 KB chunks with line-offset pagination (`/api/workspace/:slug/chunk`).
3. **Lazy Workspace Opening**: Profiles support `"Lazy"` launch mode to avoid connecting iframes or preview servers until explicitly triggered.
4. **Telemetry Visibility**: `Workbench -> Data & Telemetry` plots real Node process RSS/heap MB and workspace byte distributions.
