import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { BridgeStore } from '../src/bridge/store.js';
import { createBridgeServer } from '../src/bridge/server.js';

function startServer() {
  const store = new BridgeStore({ directory: '/tmp/jarvis-bridge-server-test' });
  const server = createBridgeServer({ store });
  return server.start({ host: '127.0.0.1', port: 0 }).then((httpServer) => ({ store, httpServer }));
}

async function pairDevice(baseUrl) {
  const codeResponse = await fetch(`${baseUrl}/bridge/pairing-code`, { method: 'POST' });
  assert.equal(codeResponse.status, 200);
  const { pairingCode } = await codeResponse.json();
  const pairResponse = await fetch(`${baseUrl}/bridge/pair`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ pairingCode })
  });
  assert.equal(pairResponse.status, 200);
  return pairResponse.json();
}

function authHeaders(device, { method, path, body } = {}) {
  const timestamp = Math.floor(Date.now() / 1000).toString();
  const nonce = crypto.randomBytes(8).toString('hex');
  const requestId = `req-${Math.random().toString(36).slice(2)}`;
  const bodyBuffer = body === undefined ? Buffer.alloc(0) : Buffer.from(JSON.stringify(body));
  const bodyHash = crypto.createHash('sha256').update(bodyBuffer).digest('hex');
  const toSign = `${timestamp}.${nonce}.${bodyHash}`;
  const signature = crypto.createHmac('sha256', device.deviceSecret).update(toSign).digest('hex');
  return {
    'x-jarvis-device-id': device.deviceId,
    'x-jarvis-timestamp': timestamp,
    'x-jarvis-nonce': nonce,
    'x-jarvis-request-id': requestId,
    'x-jarvis-signature': signature,
    ...(body !== undefined ? { 'content-type': 'application/json' } : {})
  };
}

async function authedFetch(baseUrl, device, { method, path, body } = {}) {
  const response = await fetch(`${baseUrl}${path}`, {
    method,
    headers: authHeaders(device, { method, path, body }),
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  return response;
}

test('bridge server rejects unauthenticated command polling', async () => {
  const { httpServer } = await startServer();
  const port = httpServer.address().port;
  const response = await fetch(`http://127.0.0.1:${port}/bridge/commands`);
  assert.equal(response.status, 401);
  httpServer.closeAllConnections?.();
  await new Promise((resolve) => httpServer.close(() => resolve()));
});

test('pairing code endpoint returns a code and expiry', async () => {
  const { httpServer } = await startServer();
  const port = httpServer.address().port;
  const response = await fetch(`http://127.0.0.1:${port}/bridge/pairing-code`, { method: 'POST' });
  assert.equal(response.status, 200);
  const body = await response.json();
  assert.ok(body.pairingCode);
  assert.ok(body.expiresAt > Date.now());
  httpServer.closeAllConnections?.();
  await new Promise((resolve) => httpServer.close(() => resolve()));
});

test('full device flow: pair, heartbeat, submit, poll, ack, response', async () => {
  const { httpServer, store } = await startServer();
  const baseUrl = `http://127.0.0.1:${httpServer.address().port}`;
  const device = await pairDevice(baseUrl);

  // Heartbeat
  let response = await authedFetch(baseUrl, device, { method: 'POST', path: '/bridge/heartbeat' });
  assert.equal(response.status, 200);
  let body = await response.json();
  assert.equal(body.status, 'ok');
  assert.equal(store.isOnline(), true);

  // Submit a command
  response = await authedFetch(baseUrl, device, {
    method: 'POST',
    path: '/bridge/commands',
    body: { requestId: 'req-1', command: { hello: 'world' } }
  });
  assert.equal(response.status, 201);
  body = await response.json();
  assert.equal(body.requestId, 'req-1');

  // Duplicate request id is rejected
  response = await authedFetch(baseUrl, device, {
    method: 'POST',
    path: '/bridge/commands',
    body: { requestId: 'req-1', command: { hello: 'again' } }
  });
  assert.equal(response.status, 409);

  // Poll commands
  response = await authedFetch(baseUrl, device, { method: 'GET', path: '/bridge/commands' });
  assert.equal(response.status, 200);
  body = await response.json();
  assert.equal(body.commands.length, 1);
  assert.equal(body.commands[0].requestId, 'req-1');

  // Response before ack
  response = await authedFetch(baseUrl, device, { method: 'GET', path: '/bridge/commands/req-1/response' });
  assert.equal(response.status, 200);
  body = await response.json();
  assert.equal(body.response, null);

  // Ack
  response = await authedFetch(baseUrl, device, { method: 'POST', path: '/bridge/commands/req-1/ack' });
  assert.equal(response.status, 200);

  // Duplicate ack is rejected
  response = await authedFetch(baseUrl, device, { method: 'POST', path: '/bridge/commands/req-1/ack' });
  assert.equal(response.status, 404);

  // Set a response and read it
  store.setResponse('req-1', { ok: true });
  response = await authedFetch(baseUrl, device, { method: 'GET', path: '/bridge/commands/req-1/response' });
  assert.equal(response.status, 200);
  body = await response.json();
  assert.deepEqual(body.response, { ok: true });

  httpServer.closeAllConnections?.();
  await new Promise((resolve) => httpServer.close(() => resolve()));
});

test('invalid signature is rejected', async () => {
  const { httpServer } = await startServer();
  const baseUrl = `http://127.0.0.1:${httpServer.address().port}`;
  const device = await pairDevice(baseUrl);
  const response = await fetch(`${baseUrl}/bridge/heartbeat`, {
    method: 'POST',
    headers: {
      'x-jarvis-device-id': device.deviceId,
      'x-jarvis-timestamp': Math.floor(Date.now() / 1000).toString(),
      'x-jarvis-nonce': 'n1',
      'x-jarvis-request-id': 'r1',
      'x-jarvis-signature': 'not-a-valid-signature'
    }
  });
  assert.equal(response.status, 401);
  httpServer.closeAllConnections?.();
  await new Promise((resolve) => httpServer.close(() => resolve()));
});

test('revoked device can no longer authenticate', async () => {
  const { httpServer, store } = await startServer();
  const baseUrl = `http://127.0.0.1:${httpServer.address().port}`;
  const device = await pairDevice(baseUrl);
  // Revoke self
  const revokeResponse = await authedFetch(baseUrl, device, { method: 'POST', path: `/bridge/devices/${device.deviceId}/revoke` });
  assert.equal(revokeResponse.status, 200);
  // Heartbeat should now fail
  const heartbeatResponse = await authedFetch(baseUrl, device, { method: 'POST', path: '/bridge/heartbeat' });
  assert.equal(heartbeatResponse.status, 401);
  httpServer.closeAllConnections?.();
  await new Promise((resolve) => httpServer.close(() => resolve()));
});

test('nonce replay is rejected over HTTP', async () => {
  const { httpServer } = await startServer();
  const baseUrl = `http://127.0.0.1:${httpServer.address().port}`;
  const device = await pairDevice(baseUrl);
  const timestamp = Math.floor(Date.now() / 1000).toString();
  const nonce = 'nonce-replay';
  const requestId = 'req-replay';
  const bodyHash = crypto.createHash('sha256').update(Buffer.alloc(0)).digest('hex');
  const toSign = `${timestamp}.${nonce}.${bodyHash}`;
  const signature = crypto.createHmac('sha256', device.deviceSecret).update(toSign).digest('hex');
  const headers = {
    'x-jarvis-device-id': device.deviceId,
    'x-jarvis-timestamp': timestamp,
    'x-jarvis-nonce': nonce,
    'x-jarvis-request-id': requestId,
    'x-jarvis-signature': signature
  };
  const first = await fetch(`${baseUrl}/bridge/heartbeat`, { method: 'POST', headers });
  assert.equal(first.status, 200);
  const second = await fetch(`${baseUrl}/bridge/heartbeat`, { method: 'POST', headers });
  assert.equal(second.status, 401);
  assert.equal((await second.json()).error, 'nonce replay');
  httpServer.closeAllConnections?.();
  await new Promise((resolve) => httpServer.close(() => resolve()));
});
