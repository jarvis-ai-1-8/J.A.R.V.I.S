import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { verifyDeviceRequest } from '../src/bridge/server.js';

function makeValidRequest() {
  const deviceSecret = 'a'.repeat(64);
  const timestamp = Math.floor(Date.now() / 1000).toString();
  const nonce = 'nonce-1';
  const requestId = 'req-1';
  const bodyBuffer = Buffer.from('{}');
  const bodyHash = crypto.createHash('sha256').update(bodyBuffer).digest('hex');
  const toSign = `${timestamp}.${nonce}.${bodyHash}`;
  const signature = crypto.createHmac('sha256', deviceSecret).update(toSign).digest('hex');
  return { deviceSecret, timestamp, nonce, requestId, signature, bodyBuffer };
}

test('valid device signature is accepted', () => {
  const ctx = makeValidRequest();
  const result = verifyDeviceRequest({
    deviceId: 'device-1',
    timestamp: ctx.timestamp,
    nonce: ctx.nonce,
    requestId: ctx.requestId,
    signature: ctx.signature,
    deviceSecret: ctx.deviceSecret,
    bodyBuffer: ctx.bodyBuffer,
    seenNonces: new Set(),
    seenRequestIds: new Set(),
    now: Date.now
  });
  assert.equal(result.ok, true);
  assert.equal(result.deviceId, 'device-1');
});

test('invalid signature is rejected', () => {
  const ctx = makeValidRequest();
  const result = verifyDeviceRequest({
    deviceId: 'device-1',
    timestamp: ctx.timestamp,
    nonce: ctx.nonce,
    requestId: ctx.requestId,
    signature: 'b'.repeat(64),
    deviceSecret: ctx.deviceSecret,
    bodyBuffer: ctx.bodyBuffer,
    seenNonces: new Set(),
    seenRequestIds: new Set(),
    now: Date.now
  });
  assert.equal(result.ok, false);
  assert.equal(result.error, 'invalid signature');
});

test('nonce replay is rejected', () => {
  const ctx = makeValidRequest();
  const result = verifyDeviceRequest({
    deviceId: 'device-1',
    timestamp: ctx.timestamp,
    nonce: ctx.nonce,
    requestId: ctx.requestId,
    signature: ctx.signature,
    deviceSecret: ctx.deviceSecret,
    bodyBuffer: ctx.bodyBuffer,
    seenNonces: new Set([ctx.nonce]),
    seenRequestIds: new Set(),
    now: Date.now
  });
  assert.equal(result.ok, false);
  assert.equal(result.error, 'nonce replay');
});

test('duplicate request id is rejected', () => {
  const ctx = makeValidRequest();
  const result = verifyDeviceRequest({
    deviceId: 'device-1',
    timestamp: ctx.timestamp,
    nonce: ctx.nonce,
    requestId: ctx.requestId,
    signature: ctx.signature,
    deviceSecret: ctx.deviceSecret,
    bodyBuffer: ctx.bodyBuffer,
    seenNonces: new Set(),
    seenRequestIds: new Set([ctx.requestId]),
    now: Date.now
  });
  assert.equal(result.ok, false);
  assert.equal(result.error, 'duplicate request id');
});

test('timestamp outside the allowed window is rejected', () => {
  const ctx = makeValidRequest();
  const result = verifyDeviceRequest({
    deviceId: 'device-1',
    timestamp: (Date.now() - 10 * 60 * 1000).toString(),
    nonce: ctx.nonce,
    requestId: ctx.requestId,
    signature: ctx.signature,
    deviceSecret: ctx.deviceSecret,
    bodyBuffer: ctx.bodyBuffer,
    seenNonces: new Set(),
    seenRequestIds: new Set(),
    now: Date.now
  });
  assert.equal(result.ok, false);
  assert.equal(result.error, 'timestamp outside allowed window');
});
