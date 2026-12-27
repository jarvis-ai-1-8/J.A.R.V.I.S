# MCP testing

How the MCP (Model Context Protocol) integration is tested, what each suite covers, and how
to run it. Added in Phase 7 (real MCP HTTP integration testing).

## Principles

- **Deterministic and offline.** Every automated test runs against a loopback-only HTTP
  fixture (`127.0.0.1`, ephemeral port). No test touches the internet, public MCP servers,
  API keys or external services.
- **Real request path.** Integration tests drive the production classes
  (`McpHttpTransport`, `McpClient`, `McpServerManager`, `McpToolRegistry`,
  `McpToolExecutor`, `McpExecutionHistory`) end to end. The only stand-ins are the HTTP
  server (the remote peer) and in-memory stores for secrets/permissions/metadata.
- **Security assertions, not just happy paths.** SSRF/address checks, response size limits,
  redirect rejection, secret redaction and session handling are asserted as behaviour.

## The loopback fixture

`app/src/test/java/com/jarvis/assistant/plugin/mcp/McpTestHttpServer.kt` defines:

- `MiniHttpServer` — a minimal HTTP/1.1 server bound to `127.0.0.1:0`. One handler
  function receives a `MiniHttpRequest` (method, path, lowercase headers, body) and returns
  a `MiniHttpResponse`. Setting `disconnect = true` closes the socket without responding
  (simulates a server dying mid-request). It also supplies correct reason phrases for the
  status codes the tests use.
- The fixture is shared by `McpHttpTransportTest`, `McpHttpTransportIntegrationTest` and
  `McpServerIntegrationTest` (extracted in Phase 7; behaviour unchanged).

## Suites

### `McpHttpTransportTest` (8 tests)

Transport behaviour that predates Phase 7: initialize/list round-trip, SSE event parsing,
session-expiry reconnect, request timeout, cancellation, invalid endpoint rejection,
redirect rejection, and secret non-leakage in errors.

### `McpHttpTransportIntegrationTest` (16 tests, Phase 7)

| Area | Tests |
| --- | --- |
| Round trip | initialize → notifications/initialized → tools/list → tools/call with MCP headers (`Accept`, `Content-Type`, `Mcp-Protocol-Version`, `Mcp-Session-Id`) and JSON-RPC id correlation asserted on the wire |
| Negotiation | server protocol version adopted and echoed on subsequent requests |
| Id mismatch | response with the wrong JSON-RPC `id` → `McpProtocolException` |
| Malformed JSON | non-JSON body → `McpProtocolException` |
| Non-JSON-RPC JSON | wrong `jsonrpc` version and unrecognized message shape → `McpProtocolException` |
| HTTP errors | HTTP 401 body with a bearer token → `McpTransportException` containing `[REDACTED]`, never the token |
| Stateless server | no session header ever required or sent; calls succeed |
| Session handshake | `McpClient.callTool` performs `initialize` itself when the server requires a session (fresh-client path used by `McpServerManager.executeTool`) |
| Session expiry | 404 with a session → automatic re-initialize and retry; both attempts observed |
| Disconnect | connection dropped mid-request → clean `McpTransportException`, session state intact, next call succeeds (OkHttp retry disabled so the failure is deterministic) |
| Oversized response | 600 KB body rejected with "size limit" **without being buffered in full**; a 100 KB body succeeds |
| Concurrency | 8 concurrent `callTool` calls share one session: all responses match their own request, session header constant, request ids distinct |
| Failed-request state | a protocol error mid-call leaves the session usable for the next call |
| Endpoint validation | `validateEndpointUri` rejects credentials, fragments, plain http, private literals, cloud-metadata IPs, loopback-without-opt-in, and hostnames resolving (via injected DNS) to private addresses; approved shapes pass |
| DNS rebinding (TOCTOU) | injected resolver returns a public answer for validation and a private answer at connect time → connection blocked, message contains "not allowed", resolution observed at least twice |
| Address matrix | `validateConnectionAddresses`: public IPv4/IPv6 allowed; RFC1918, link-local/metadata, CGNAT, loopback, unspecified, multicast blocked; IPv6 ULA/link-local/loopback handled; loopback answers allowed only for loopback hosts; `allowPrivateHosts` escape hatch honored |

### `McpServerIntegrationTest` (8 tests, Phase 7)

Full stack over the same fixture (manager + registry + executor + client + transport):

1. ALLOW tool executes end to end with wire assertions (session header, arguments) and a
   history entry recorded.
2. ASK tool returns `CONFIRMATION_REQUIRED` with zero HTTP calls until confirmed, then
   executes and records `confirmed = true`.
3. Session-requiring server: `manager.executeTool` (fresh client per call) completes its
   own handshake and the call carries a valid session.
4. Disconnect refuses execution (no HTTP), reconnect restores it.
5. Tool-list refresh picks up a tool added by the server, `changed = true`, registry
   generation bumps, new tool resolves by namespaced name.
6. Deletion while connected wipes bearer token and header secrets, clears permissions,
   drops tools from the registry and blocks further execution with no further HTTP.
7. Disabled server: connect refused, executor denies, manager refuses, no HTTP, registry
   registers nothing.
8. Permission changes (ALLOW → DENY → ASK → DENY) take effect on the very next call with
   no reconnect; the next refresh applies DENY-listing.

### `GeminiLiveMcpReconnectTest` (6 tests, Phase 7)

Drives `GeminiLiveWebSocket.notifyMcpRegistryChanged` with a recorded `WebSocket` stand-in
(reflection sets the private session state): a generation change on a live session closes
the socket with `(1000, "MCP tool registry changed")`; same generation, provider failure,
no live session, manually-stopped session and no-provider cases never close.

**Honest limitation:** the real reconnect (new WebSocket dial and setup message) requires a
live Gemini session and is not exercised; these tests verify the trigger logic only.

### Pre-existing MCP suites

`McpJsonRpcCodecTest`, `McpSchemaMapperTest`, `McpModelsValidationTest`,
`McpServerManagerTest`, `McpServerStoreTest`, `McpToolRegistryTest`, `McpToolExecutorTest`,
`McpExecutionHistoryTest`, `McpGeminiDeclarationComposerTest`,
`GeminiLiveMcpDeclarationsTest`.

## Running the tests

```bash
./gradlew :app:testDebugUnitTest --offline \
  -Pandroid.aapt2FromMavenOverride=/path/to/aapt2 --console=plain
```

Filter to MCP only:

```bash
./gradlew :app:testDebugUnitTest --offline \
  -Pandroid.aapt2FromMavenOverride=/path/to/aapt2 --console=plain \
  --tests "com.jarvis.assistant.plugin.mcp.*" \
  --tests "com.jarvis.assistant.network.GeminiLiveMcp*"
```

Results are written to `app/build/test-results/testDebugUnitTest/`.

`app/build.gradle.kts` sets `testOptions { unitTests.isReturnDefaultValues = true }` so
Android stubs used on tested paths (`android.util.Log` in `GeminiLiveWebSocket`) return
defaults instead of throwing "not mocked". This affects unit tests only.

## Manual external-server check (Phase 7)

Run once, by hand, after the local suite is green — never part of the automated suite:

```bash
curl -sS -X POST "https://mcp.deepwiki.com/mcp" \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"manual-check","version":"0"}}}'
# then tools/list with the returned Mcp-Session-Id header, if the server issued one
```

Phase 7 result: `initialize` → HTTP 200 (DeepWiki MCP 4.0.2, protocol `2025-06-18`,
SSE-framed, stateless — no session header issued), `tools/list` → HTTP 200 with 3 tools.
No tool was executed. **Manual check: PASSED.**

## Protections under test (do not weaken)

- Endpoint validation: https-only (http only for approved loopback hosts with explicit
  opt-in), no credentials, no fragments, no private/reserved hosts unless explicitly
  allowed.
- Connection-time address validation (DNS-rebinding/TOCTOU): every address OkHttp resolves
  for a connection is re-checked against the same private/reserved rules; loopback answers
  are allowed only for loopback endpoint hosts. Rejection surfaces as
  `McpTransportException` ("not allowed"), never as a connection.
- Response size cap (`MAX_RESPONSE_CHARS`) enforced with a bounded read — an oversized body
  is rejected without buffering it entirely; error bodies are read bounded (500 bytes).
- Redirects disabled (3xx is an error).
- Secrets: bearer tokens and secret headers live in the secret store, never in metadata or
  logs; error messages redact `Bearer …` values.
- Session state: expiry (404 with session) clears the session and forces re-initialize;
  failed requests do not corrupt the session; concurrent requests share it safely.

## Known gaps

- No STDIO-managed transport execution tests: STDIO servers are not executable in Phase 7
  (by design; Phase 10 covers optional managed STDIO without weakening Android security).
- No OAuth flow tests (Phase 9).
- No live Gemini reconnect test (needs a real session; trigger logic is covered).
- SSE is covered by `McpHttpTransportTest`, not re-duplicated in the integration suite.
