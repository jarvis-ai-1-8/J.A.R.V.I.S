import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHealthServer } from '../src/health/server.js';

test('health endpoint returns JSON status without private details', async () => {
  const server = createHealthServer({
    host: '127.0.0.1',
    port: 0,
    path: '/health',
    getStatus: () => ({ discord: { connected: true }, android: { connected: false } })
  });
  const instance = await server.start();
  const port = instance.address().port;
  const response = await fetch(`http://127.0.0.1:${port}/health`);
  assert.equal(response.status, 200);
  const body = await response.json();
  assert.equal(body.status, 'ok');
  assert.equal(body.service, 'jarvis-discord-backend');
  assert.equal(body.discord.connected, true);
  assert.equal(body.android.connected, false);
  assert.ok(!('token' in body));
  assert.ok(!('secret' in body));
  await server.stop();
});
