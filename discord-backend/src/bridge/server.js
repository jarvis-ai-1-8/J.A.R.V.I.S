import http from 'node:http';
import https from 'node:https';
import tls from 'node:tls';
import crypto from 'node:crypto';
import { createRateLimiter } from './rateLimit.js';

const AUTH_HEADERS = {
  deviceId: 'x-jarvis-device-id',
  timestamp: 'x-jarvis-timestamp',
  nonce: 'x-jarvis-nonce',
  requestId: 'x-jarvis-request-id',
  signature: 'x-jarvis-signature'
};

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on('data', (chunk) => chunks.push(chunk));
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

function sendJson(res, status, body) {
  res.writeHead(status, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(body));
}

function sendError(res, status, message) {
  sendJson(res, status, { error: message });
}

function parseJsonBody(buffer) {
  if (!buffer || buffer.length === 0) return {};
  try {
    return JSON.parse(buffer.toString('utf8'));
  } catch {
    throw new Error('Invalid JSON body');
  }
}

export function verifyDeviceRequest({ deviceId, timestamp, nonce, requestId, signature, deviceSecret, bodyBuffer, seenNonces, seenRequestIds, now }) {
  if (!deviceId || !timestamp || !nonce || !requestId || !signature) {
    return { ok: false, error: 'missing required headers' };
  }
  if (seenNonces.has(nonce)) return { ok: false, error: 'nonce replay' };
  if (seenRequestIds.has(requestId)) return { ok: false, error: 'duplicate request id' };
  const timestampValue = Number(timestamp);
  if (!Number.isInteger(timestampValue) || timestampValue < 0 || Math.abs(now() / 1000 - timestampValue) > 5 * 60) {
    return { ok: false, error: 'timestamp outside allowed window' };
  }
  const bodyHash = crypto.createHash('sha256').update(bodyBuffer).digest('hex');
  const toSign = `${timestamp}.${nonce}.${bodyHash}`;
  const expected = crypto.createHmac('sha256', deviceSecret).update(toSign).digest('hex');
  const expectedBuf = Buffer.from(expected, 'hex');
  const signatureBuf = Buffer.from(signature, 'hex');
  if (expectedBuf.length !== signatureBuf.length || !crypto.timingSafeEqual(expectedBuf, signatureBuf)) {
    return { ok: false, error: 'invalid signature' };
  }
  seenNonces.add(nonce);
  seenRequestIds.add(requestId);
  return { ok: true, deviceId };
}

export function createBridgeServer({ store, logger, executeCommand }) {
  const seenNonces = new Set();
  const seenRequestIds = new Set();
  const rateLimiter = createRateLimiter();

  function audit(event, fields = {}) {
    if (logger && typeof logger.info === 'function') {
      logger.info(`bridge:${event}`, fields);
    }
  }

  async function authenticate(req, res, bodyBuffer) {
    const deviceId = req.headers[AUTH_HEADERS.deviceId];
    const timestamp = req.headers[AUTH_HEADERS.timestamp];
    const nonce = req.headers[AUTH_HEADERS.nonce];
    const requestId = req.headers[AUTH_HEADERS.requestId];
    const signature = req.headers[AUTH_HEADERS.signature];
    if (!deviceId || !timestamp || !nonce || !requestId || !signature) {
      sendError(res, 401, 'missing required device headers');
      return null;
    }
    const device = store.getDevice(deviceId);
    if (!device || device.revoked) {
      sendError(res, 401, 'device not found or revoked');
      audit('authRejected', { reason: 'device not found or revoked' });
      return null;
    }
    const result = verifyDeviceRequest({
      deviceId,
      timestamp,
      nonce,
      requestId,
      signature,
      deviceSecret: device.secret,
      bodyBuffer: bodyBuffer || Buffer.alloc(0),
      seenNonces,
      seenRequestIds,
      now: Date.now
    });
    if (!result.ok) {
      sendError(res, 401, result.error);
      audit('authRejected', { reason: result.error });
      return null;
    }
    return { deviceId };
  }

  async function handlePairingCode(req, res) {
    const result = store.createPairingCode();
    sendJson(res, 200, result);
  }

  async function handlePair(req, res, bodyBuffer) {
    let body;
    try {
      body = parseJsonBody(bodyBuffer);
    } catch (error) {
      sendError(res, 400, error.message);
      return;
    }
    if (!body || typeof body.pairingCode !== 'string' || body.pairingCode.trim() === '') {
      sendError(res, 400, 'pairingCode is required');
      return;
    }
    const redeemed = store.redeemPairingCode(body.pairingCode.trim());
    if (!redeemed) {
      sendError(res, 404, 'invalid or expired pairing code');
      return;
    }
    sendJson(res, 200, redeemed);
    audit('pair', { deviceId: redeemed.deviceId });
  }

  async function handleHeartbeat(req, res, deviceId) {
    const device = store.getDevice(deviceId);
    if (device) device.online = true;
    sendJson(res, 200, { status: 'ok' });
  }

  async function handleGetCommands(req, res, deviceId) {
    const commands = store.getCommandsForDevice(deviceId).map((entry) => ({
      requestId: entry.requestId,
      command: entry.command
    }));
    sendJson(res, 200, { commands });
  }

  async function handleSubmitCommand(req, res, deviceId, bodyBuffer) {
    let body;
    try {
      body = parseJsonBody(bodyBuffer);
    } catch (error) {
      sendError(res, 400, error.message);
      return;
    }
    if (!body || typeof body.requestId !== 'string' || body.requestId.trim() === '') {
      sendError(res, 400, 'requestId is required');
      return;
    }
    if (!body || typeof body.command !== 'object' || body.command === null || Array.isArray(body.command)) {
      sendError(res, 400, 'command must be an object');
      return;
    }
    const requestId = body.requestId.trim();
    try {
      store.addCommand({ requestId, deviceId, command: body.command });
    } catch (error) {
      sendError(res, 409, error.message);
      return;
    }
    audit('commandSubmitted', { requestId, deviceId, action: body.command?.action });
    if (typeof executeCommand === 'function') {
      try {
        const response = await executeCommand(body.command, { deviceId, requestId });
        store.setResponse(requestId, response && typeof response === 'object' ? response : { ok: false, message: 'Invalid command response.' });
      } catch (error) {
        store.setResponse(requestId, { ok: false, message: 'Command execution failed.' });
        audit('commandExecutionFailed', { requestId });
      }
    }
    sendJson(res, 201, { ok: true, requestId });
  }

  async function handleAck(req, res, deviceId, requestId) {
    const entry = store.getCommand(requestId);
    if (!entry || entry.deviceId !== deviceId || entry.status !== 'pending') {
      sendError(res, 404, 'unknown request id');
      return;
    }
    store.ackCommand(requestId);
    sendJson(res, 200, { ok: true });
    audit('commandAcked', { requestId });
  }

  async function handleGetResponse(req, res, deviceId, requestId) {
    const entry = store.getCommand(requestId);
    if (!entry || entry.deviceId !== deviceId) {
      sendError(res, 404, 'unknown request id');
      return;
    }
    sendJson(res, 200, { response: entry.response ?? null });
  }

  async function handleRevoke(req, res, deviceId) {
    store.revokeDevice(deviceId);
    sendJson(res, 200, { ok: true });
    audit('deviceRevoked', { deviceId });
  }

  function matchRoute(url, method) {
    if (url.pathname === '/bridge/pairing-code' && method === 'POST') {
      return { name: 'pairingCode' };
    }
    if (url.pathname === '/bridge/pair' && method === 'POST') {
      return { name: 'pair' };
    }
    if (url.pathname === '/bridge/heartbeat' && method === 'POST') {
      return { name: 'heartbeat' };
    }
    if (url.pathname === '/bridge/commands' && method === 'GET') {
      return { name: 'commands' };
    }
    if (url.pathname === '/bridge/commands' && method === 'POST') {
      return { name: 'submitCommand' };
    }
    const ackMatch = url.pathname.match(/^\/bridge\/commands\/([^/]+)\/ack$/);
    if (ackMatch && method === 'POST') {
      return { name: 'ack', requestId: ackMatch[1] };
    }
    const responseMatch = url.pathname.match(/^\/bridge\/commands\/([^/]+)\/response$/);
    if (responseMatch && method === 'GET') {
      return { name: 'response', requestId: responseMatch[1] };
    }
    const revokeMatch = url.pathname.match(/^\/bridge\/devices\/([^/]+)\/revoke$/);
    if (revokeMatch && method === 'POST') {
      return { name: 'revoke', deviceId: revokeMatch[1] };
    }
    return null;
  }

  function createRequestHandler() {
    return async (req, res) => {
      try {
        const url = new URL(req.url || '/', 'http://localhost');
        const matched = matchRoute(url, req.method);
        if (!matched) {
          sendError(res, 404, 'Not Found');
          return;
        }
        const clientIp = req.socket.remoteAddress || 'unknown';
        if (!rateLimiter(clientIp)) {
          sendError(res, 429, 'rate limit exceeded');
          return;
        }
        const bodyBuffer = await readBody(req);
        if (matched.name === 'pairingCode') {
          await handlePairingCode(req, res);
          return;
        }
        if (matched.name === 'pair') {
          await handlePair(req, res, bodyBuffer);
          return;
        }
        const auth = await authenticate(req, res, bodyBuffer);
        if (!auth) return;
        if (matched.name === 'heartbeat') {
          await handleHeartbeat(req, res, auth.deviceId);
        } else if (matched.name === 'commands') {
          await handleGetCommands(req, res, auth.deviceId);
        } else if (matched.name === 'submitCommand') {
          await handleSubmitCommand(req, res, auth.deviceId, bodyBuffer);
        } else if (matched.name === 'ack') {
          await handleAck(req, res, auth.deviceId, matched.requestId);
        } else if (matched.name === 'response') {
          await handleGetResponse(req, res, auth.deviceId, matched.requestId);
        } else if (matched.name === 'revoke') {
          if (auth.deviceId !== matched.deviceId) {
            sendError(res, 403, 'device cannot revoke another device');
            return;
          }
          await handleRevoke(req, res, auth.deviceId);
        }
      } catch (error) {
        console.error('Bridge server error:', error);
        sendError(res, 500, 'internal server error');
      }
    };
  }

  return {
    async start({ host = '127.0.0.1', port = 0, useTls = false, tlsOptions = {} } = {}) {
      return new Promise((resolve, reject) => {
        const transport = useTls ? https : http;
        const server = transport.createServer(createRequestHandler(), useTls ? tlsOptions : undefined);
        server.on('error', reject);
        if (useTls) {
          server.on('tlsClientError', reject);
        }
        server.listen(port, host, () => resolve(server));
      });
    },
    stop(server) {
      if (server && typeof server.close === 'function') {
        server.close();
      }
    }
  };
}
