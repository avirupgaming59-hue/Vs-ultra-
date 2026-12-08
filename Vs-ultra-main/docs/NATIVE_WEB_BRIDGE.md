# Native <-> Web Bridge Protocol

## Versioned Message Envelope (`protocolVersion: 1`)
Implemented in `src/bridge/protocol.ts`, `src/bridge/nativeBridge.ts`, and `server.ts` (`POST /api/bridge`):

```json
{
  "protocolVersion": 1,
  "requestId": "br_...",
  "module": "filesystem | terminal | git | server | database | diagnostics",
  "action": "list | mkdir | rename | copy | chunk | exec | status | health | project",
  "payload": {},
  "timestamp": 1795979700000
}
```

## Safeguards
- **Payload Ceiling**: Enforces `MAX_BRIDGE_PAYLOAD_BYTES` (2 MiB).
- **Schema Validation**: Rejects unsupported `protocolVersion`, invalid module names, or malformed `action` strings before dispatch.
- **Timeout & Cancellation**: Client `invokeBridge()` supports `AbortSignal` cancellation and configurable timeouts (`15000ms` default).
- **Dual Transport**: Uses `window.vsshellBridge.sendRequest()` when hosted inside an Android WebView container and `/api/bridge` HTTP JSON over loopback otherwise.
