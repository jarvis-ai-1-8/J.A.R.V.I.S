import { test } from 'node:test';
import assert from 'node:assert/strict';
import { redact } from '../src/redact.js';

const secret = 'super-secret-token';

test('redact removes known secret values', () => {
  const result = redact({ token: secret, message: `hello ${secret}` }, [secret]);
  assert.equal(result.token, '[REDACTED]');
  assert.ok(result.message.includes('[REDACTED]'));
});

test('redact redacts Bearer and Discord token strings', () => {
  const bearer = redact('Bearer abc.def');
  assert.ok(bearer.includes('[REDACTED]'));
  const token = redact('abc.def.ghi');
  assert.equal(token, '[REDACTED]');
});

test('redact redacts secret-like keys recursively', () => {
  const result = redact({ nested: { apiKey: 'x', safe: 'ok' } });
  assert.equal(result.nested.apiKey, '[REDACTED]');
  assert.equal(result.nested.safe, 'ok');
});
