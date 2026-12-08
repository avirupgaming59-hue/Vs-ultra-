# Localhost & Managed Server Architecture

## Loopback Engine (`server/workspaceRuntime.ts`)
- Binds managed HTTP workspace servers strictly to `127.0.0.1:<port>` while avoiding container control/app ports (`3000`, `8000`, `8080`).
- Automatically allocates the next available free port if a requested port is occupied, tracking lifecycle (`STOPPED`, `STARTING`, `RUNNING`, `RUNNING_UNVERIFIED`, `FAILED`) and latency via live `GET /health` HTTP probes.
- Supports 10 preconfigured full-stack starter scaffolds executed via the 22-step workflow (`POST /api/workflow/execute`) and persisted in `ManagedServerRecord` browser storage.
- Exposes same-origin preview URLs (`/preview/:slug/*`) so web previews run cleanly even behind reverse proxies or embedded iframes.
