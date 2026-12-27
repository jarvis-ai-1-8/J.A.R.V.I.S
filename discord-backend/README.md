# discord-backend

Standalone Node.js Discord gateway backend for JARVIS AI.

It connects to the Discord Gateway with `discord.js`, registers guild-scoped `/jarvis` commands, enforces an owner Discord user ID allowlist and a guild allowlist, keeps structured redacted logs, and exposes a loopback health/status endpoint.

Gateway reconnection is provided by `discord.js`; the backend logs shard disconnect/reconnecting events and keeps the health status in sync with the client state.

## Configuration

Set these environment variables (or put them in `.env` and use `npm run start:local`):

| Variable | Required | Default | Description |
| --- | --- | --- | --- |
| `DISCORD_BOT_TOKEN` | Yes | — | Discord bot token. Required for login; never logged. |
| `DISCORD_OWNER_IDS` | Yes | — | Comma-separated Discord user IDs allowed to use the JARVIS commands. |
| `DISCORD_ALLOWED_GUILD_IDS` | Yes | — | Comma-separated Discord guild IDs where the commands are registered. |
| `LOG_LEVEL` | No | `info` | `debug`, `info`, `warn`, or `error`. |
| `HEALTH_HOST` | No | `127.0.0.1` | Health endpoint bind host. |
| `HEALTH_PORT` | No | `3000` | Health endpoint port. |
| `HEALTH_PATH` | No | `/health` | Health endpoint path. |
| `HEALTH_TLS_CERT` | No | — | TLS certificate path for the health endpoint. |
| `HEALTH_TLS_KEY` | No | — | TLS private key path for the health endpoint. Set both together if you want direct HTTPS. |
| `BRIDGE_HOST` | No | `127.0.0.1` | Bridge API bind host. |
| `BRIDGE_PORT` | No | `3001` | Bridge API port. |
| `BRIDGE_TLS_CERT` | No | — | TLS certificate path for the bridge API. Set only with `BRIDGE_TLS_KEY`. |
| `BRIDGE_TLS_KEY` | No | — | TLS private key path for the bridge API. Set only with `BRIDGE_TLS_CERT`. |

The bot token must never be committed. `.env` is ignored by `discord-backend/.gitignore`; use `.env.example` as a template.

## Commands

The backend registers two guild-scoped slash commands:

- `/jarvis status`
  - Shows the bot gateway connection status and the backend's view of the Android JARVIS connection status.
- `/jarvis ask <message>`
  - Registers the command schema only.
  - Returns a clear `NOT CONNECTED` response; it does not call Gemini or Android.

Only the configured owner Discord user IDs in the configured guilds can use these commands. Bot accounts, non-owner users, DMs, and guilds outside the allowlist are ignored.

## Bridge API

The backend also exposes a loopback HTTP API for the Android device. It uses HMAC-SHA256 request signing with a per-device secret, timestamp validation, nonce replay protection, and request-id duplicate protection. The bridge API supports optional direct HTTPS via `BRIDGE_TLS_CERT` and `BRIDGE_TLS_KEY` (set both together).

Endpoints:

- `POST /bridge/pairing-code` — generate a single-use pairing code (valid for 5 minutes).
- `POST /bridge/pair` — redeem a pairing code and receive `deviceId` and `deviceSecret`.
- `POST /bridge/heartbeat` — mark the authenticated device online.
- `GET /bridge/commands` — list pending commands for the authenticated device.
- `POST /bridge/commands` — submit a command for the authenticated device (`{ "requestId": "...", "command": {...} }`).
- `POST /bridge/commands/:requestId/ack` — acknowledge a command (only the owning device).
- `GET /bridge/commands/:requestId/response` — get the stored response for a command, if any (only the owning device).
- `POST /bridge/devices/:deviceId/revoke` — revoke a device (only the device itself may revoke).

All endpoints except `/bridge/pairing-code` and `/bridge/pair` require device authentication headers:

- `X-Jarvis-Device-Id`
- `X-Jarvis-Timestamp` (unix seconds)
- `X-Jarvis-Nonce`
- `X-Jarvis-Request-Id`
- `X-Jarvis-Signature` (hex HMAC-SHA256 over `timestamp.nonce.bodyHash`)

Command payloads are limited to 64 KiB and expire after 10 minutes. Commands are single-delivery: they remain pending until acknowledged, and duplicate request IDs are rejected.

## Health endpoint

The health endpoint is optional for deployment. It binds to `127.0.0.1` by default and returns JSON with only non-sensitive status fields:

```json
{
  "status": "ok",
  "service": "jarvis-discord-backend",
  "discord": { "connected": false },
  "android": { "connected": false }
}
```

For production, terminate TLS at a reverse proxy or set `HEALTH_TLS_CERT` and `HEALTH_TLS_KEY` together.

## Tests

Run the unit tests with:

```bash
npm test
```

The tests do not require a live Discord token. The local `.env` loader uses Node’s `--env-file` support, so Node >= 20.6 is required.

## Security notes

- The bot token is only read from the environment.
- Logs are structured JSON and redacted; tokens and other secret-like values are removed.
- No private Discord details are returned by the health endpoint.
- No arbitrary shell execution is performed.
- There is no public unauthenticated command endpoint; commands are Discord slash commands only.
- The bridge API is rate limited (default 100 requests per minute per client IP) and logs redacted audit events for pairing, authentication failures, command submission, acknowledgement, and revocation.
- Bridge state is persisted to `data/bridge-state.json` with file mode `0600` in a directory with mode `0700`; only device secret hashes are persisted.
- Device secrets are 256-bit random values; the backend stores only their SHA-256 hash for persistence.
