import { test } from 'node:test';
import assert from 'node:assert/strict';
import { BridgeStore } from '../src/bridge/store.js';

function createStore() {
  return new BridgeStore({ directory: '/tmp/jarvis-bridge-store-test' });
}

test('pairing code is single use and redeem creates a device', async () => {
  const store = createStore();
  const code = store.createPairingCode().pairingCode;
  const first = store.redeemPairingCode(code);
  assert.ok(first);
  assert.ok(first.deviceId);
  assert.ok(first.deviceSecret);
  assert.equal(store.redeemPairingCode(code), null);
});

test('expired pairing code cannot be redeemed', () => {
  const store = createStore();
  const code = store.createPairingCode().pairingCode;
  const record = store.pairingCodes.get(code);
  record.expiresAt = Date.now() - 1;
  assert.equal(store.redeemPairingCode(code), null);
});

test('command queue supports add, poll, ack, and response', () => {
  const store = createStore();
  store.addDevice({ deviceId: 'device-1', secret: 'secret' });
  const requestId = 'req-1';
  store.addCommand({ requestId, deviceId: 'device-1', command: { hello: 'world' } });
  const commands = store.getCommandsForDevice('device-1');
  assert.equal(commands.length, 1);
  assert.equal(commands[0].requestId, requestId);
  assert.ok(store.ackCommand(requestId));
  store.setResponse(requestId, { ok: true });
  assert.deepEqual(store.getResponse(requestId), { ok: true });
});

test('duplicate request ids are rejected', () => {
  const store = createStore();
  store.addDevice({ deviceId: 'device-1', secret: 'secret' });
  store.addCommand({ requestId: 'req-1', deviceId: 'device-1', command: {} });
  assert.throws(() => store.addCommand({ requestId: 'req-1', deviceId: 'device-1', command: {} }), /Duplicate request id/);
});

test('command payload over the size limit is rejected', () => {
  const store = createStore();
  assert.throws(() => store.addCommand({ requestId: 'req-big', deviceId: 'device-1', command: { data: 'x'.repeat(70000) } }), /exceeds maximum size/);
});

test('command validation rejects bad requestId, command, or deviceId', () => {
  const store = createStore();
  assert.throws(() => store.addCommand({ requestId: '', deviceId: 'd', command: {} }), /requestId is required/);
  assert.throws(() => store.addCommand({ requestId: 'r', deviceId: 'd', command: 'str' }), /command must be an object/);
  assert.throws(() => store.addCommand({ requestId: 'r', deviceId: '', command: {} }), /deviceId is required/);
});

test('expired command is not returned by poll', () => {
  const store = createStore();
  store.addDevice({ deviceId: 'device-1', secret: 'secret' });
  store.addCommand({ requestId: 'req-1', deviceId: 'device-1', command: {} });
  const entry = store.getCommand('req-1');
  entry.expiresAt = Date.now() - 1;
  assert.equal(store.getCommandsForDevice('device-1').length, 0);
});

test('revoked device is rejected', () => {
  const store = createStore();
  store.addDevice({ deviceId: 'device-1', secret: 'secret' });
  store.revokeDevice('device-1');
  assert.equal(store.getDevice('device-1').revoked, true);
});

test('isOnline reflects online flag and revoked devices are not online', () => {
  const store = createStore();
  store.addDevice({ deviceId: 'device-1', secret: 's' });
  assert.equal(store.isOnline(), false);
  store.getDevice('device-1').online = true;
  assert.equal(store.isOnline(), true);
  store.revokeDevice('device-1');
  assert.equal(store.isOnline(), false);
});
