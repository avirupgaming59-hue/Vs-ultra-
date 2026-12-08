# Filesystem & Web Preview Integration

## Sandboxed Workspace Storage
- Workspace files are stored per slug under `os.tmpdir()/vsshell-runtime/workspaces/<slug>`.
- Path canonicalization (`resolveSafePath`) prevents escape outside the workspace root.

## Supported Operations (`server.ts` & `server/workspaceRuntime.ts`)
- `GET /api/workspace/:slug/files`: Returns files, directories, sizes, timestamps, binary flags, and chunk truncation indicators.
- `POST /api/workspace/:slug/files`: Creates/updates UTF-8 text files (supporting Bengali/English and multilingual scripts) or base64 binary media assets.
- `POST /api/workspace/:slug/mkdir`, `rename`, `copy`, `DELETE /files`: Full folder/file hierarchy management.
- `GET /api/workspace/:slug/chunk`: Paginated 200-line slice reading for large text/log files.

## Specialized File Viewers (`src/components/SpecializedViewers.tsx`)
- Markdown (headings, code copy, tables, Mermaid edge flow preview, UTF-8 Bengali/English)
- JSON collapsible tree explorer
- CSV sortable/filterable data table
- SVG vector preview, PNG/JPG/WebP/GIF zoom & rotation viewer, PDF embed, and HTML5 Audio/Video players.
