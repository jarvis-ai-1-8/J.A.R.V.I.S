# MCP OAuth 2.1 authorization (Phase 9)

This document describes the OAuth 2.1 authorization support for remote (Streamable HTTP)
MCP servers in JARVIS, what providers it supports, what it deliberately refuses, and
which limitations remain.

## What is supported

| Area | Implementation |
| --- | --- |
| Grant | Authorization Code + PKCE `S256` (RFC 7636). No implicit or password flows. |
| Client type | **Public** client only. No `client_secret` is ever accepted, stored or sent. |
| Redirect | Private-use scheme `jarvismcp://oauth/callback` (RFC 8252 §7.1 style), handled by `McpOAuthRedirectActivity`. |
| Browser | Android Custom Tabs (`androidx.browser`), external user agent only — never an in-app WebView. |
| Protected-resource metadata | RFC 9728 `/.well-known/oauth-protected-resource` (with path suffix), or the URL from a `WWW-Authenticate` hint. Falls back to the resource origin when absent. |
| Authorization-server metadata | RFC 8414 `/.well-known/oauth-authorization-server` with path insertion (§3.3) and issuer match; OIDC `/.well-known/openid-configuration` as fallback. |
| Manual endpoints | Optional `oauth_authorization_url` / `oauth_token_url` when a provider publishes no metadata. Still validated by the same https/SSRF policy. |
| Dynamic client registration | RFC 7591 when no client id is configured. Requests `token_endpoint_auth_method=none`. A server that returns a `client_secret` is treated as a confidential client and rejected (see below). |
| Resource indicator | RFC 8707 `resource` is sent on the authorization request, code exchange and refresh. |
| Token storage | Encrypted `McpSecretStore` (`SecureTokenStore` / `EncryptedSharedPreferences`) under `oauth_tokens` per server. The metadata store holds only the public client id, endpoints and scopes. |
| Expiry | `expires_in` / `expires_at` are parsed; a 60 s refresh skew triggers a refresh on the next request. A missing/absurd expiry is treated as "no known expiry", never trusted. |
| Refresh | Refresh-token grant; a new `refresh_token` rotates and replaces the stored one, an absent one keeps the existing token. |
| Refresh failure | `invalid_grant`/`invalid_token` clears the stored credentials (the user is asked to authorize again). Transient failures keep credentials and send the existing token; the server decides. |
| Disconnect | Best-effort RFC 7009 revocation when the server publishes `revocation_endpoint`, then unconditional local credential deletion. Deletion happens even when revocation fails. |
| Server deletion | Removing an MCP server also clears its stored OAuth tokens. |

## Flow

1. Plugin Center ▸ Add MCP Server: choose **OAuth 2.1 (browser sign-in)** and optionally
   enter a public client id, scopes, or manual authorization/token endpoints.
2. Open the server details and press **Authorize**.
3. Metadata is discovered (or taken from the manual endpoints). If no client id is set, a
   public client is registered and the returned `client_id` is saved as non-secret metadata.
4. A fresh `state` and PKCE verifier are generated (memory only). The authorization URL
   carries `response_type=code`, `client_id`, exact `redirect_uri`, `state`,
   `code_challenge`, `code_challenge_method=S256`, `resource` and optional `scope`.
5. The Custom Tab opens the provider. The redirect activity returns the callback URI to
   `McpOAuthCoordinator`, which accepts only an exact redirect match.
6. The callback is validated: exact scheme/authority/path, no fragment, `state` compared
   in constant time, and a provider `error` is honoured only after `state` matched.
7. The code is exchanged with the PKCE `code_verifier`; tokens are stored encrypted.
8. On every MCP request for an OAuth server, the transport asks the handle for a usable
   access token (refreshing if expired) and adds `Authorization: Bearer …` only to the
   MCP request. Anything else is unchanged.

The attempt lives only in memory. If the app process dies mid-flow the user simply starts
again; no verifier, state or code is persisted.

## Configuration fields

Stored as non-secret server metadata:

- `oauth_client_id` — public client id (or left blank for dynamic registration)
- `oauth_authorization_url` — optional manual authorization endpoint
- `oauth_token_url` — optional manual token endpoint
- `oauth_scopes` — optional space-separated scopes

Tokens (`access_token`, `refresh_token`, expiry, token endpoint, client id, resource) are
stored only in the encrypted secret store. There is no UI field for a client secret.

## Security posture

- Reuses the Phase 7 endpoint and DNS protections: `https` required (plain `http` only for
  approved loopback hosts, never for OAuth endpoints), credentials/fragments rejected in
  URLs, private/reserved hosts blocked at URL-validation time **and** at connection-time
  DNS resolution (DNS-rebinding defense).
- Bounded responses: 256 KB for metadata GETs, 64 KB for token/registration/revocation
  POSTs; 15 s connect/read/write timeouts and a 20 s request timeout.
- OAuth traffic runs off the main thread; failures are turned into sanitized messages and
  never crash the UI.
- A managed OAuth `Authorization` header always wins over a user-entered `Authorization`
  header on the same server.
- Error text and outcome messages are redacted with `McpSanitizer` before display; tokens
  are never logged, shown in history, or sent to Gemini or any AI model. Rows and dialogs
  show only state and relative expiry ("Authorized — expires in 45 min").
- Unauthenticated (`NONE`) and bearer-token MCP servers take exactly the same code paths as
  before Phase 9.

## Unsupported provider cases (documented, not worked around)

These are refused with an explicit error instead of an insecure or invented workaround:

- **Confidential clients that require a `client_secret`.** An Android app cannot keep a
  client secret confidential, and JARVIS never stores or transmits one. If dynamic
  client registration returns a `client_secret`, or a provider only offers confidential
  clients, authorization stops with: *"This authorization server issues a confidential
  client (client secret). Confidential clients cannot be used safely by this Android app
  and are not supported."* Use a provider that supports public clients with PKCE, or a
  static public client id issued by the provider.
- **Providers that only advertise PKCE `plain`** (or none) — `S256` is required.
- **Providers that do not offer the `authorization_code` grant** (e.g. client-credentials
  only).
- **Providers that reject a private-use redirect scheme** (`jarvismcp://…`) and only
  accept `https` or loopback redirect URIs.
- **Non-Bearer token types** (e.g. `mac`, `DPoP`-only variants).
- **Providers without metadata discovery and without manual endpoints** — nothing to
  discover is reported cleanly.
- **OAuth on STDIO transport** — not supported (managed STDIO is not executable in this
  build).
- **Dynamic client registration is optional.** Providers that do not expose a
  `registration_endpoint` need a pre-registered public client id entered in the server
  configuration.

Not implemented in Phase 9: DPoP, mTLS-bound tokens, PAR/JAR, token introspection, and
persisting an in-flight authorization across process death.

## Tests

Deterministic unit tests (no network, fake HTTP port, injected clock) live in
`app/src/test/java/com/jarvis/assistant/plugin/mcp/`:

- `McpOAuthPkceTest` — RFC 7636 vector, verifier charset/length, state uniqueness.
- `McpOAuthClientTest` — authorization-request parameters and callback validation
  (state, redirect, error, malformed, oversized).
- `McpOAuthDiscoveryTest` — protected-resource metadata, WWW-Authenticate hint, origin and
  OIDC fallbacks, issuer match, PKCE/grant checks, https/private-host rejection, multiple
  candidates.
- `McpOAuthTokenFlowTest` — code exchange, token parsing, expiry, refresh and rotation,
  invalid_grant, transient failure, vault, disconnect/revocation.
- `McpOAuthCoordinatorTest` — redirect hand-off matching, superseding and cancellation.
- `McpOAuthServerConfigTest` — OAuth metadata persistence, token/metadata separation,
  deletion cleanup, backward compatibility.
- `McpOAuthUiTest` — authentication status text.

No live provider was called by the automated tests; provider behaviour is simulated.
