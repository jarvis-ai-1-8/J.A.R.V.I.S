import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRateLimiter } from '../src/bridge/rateLimit.js';

test('rate limiter allows up to max requests then rejects for the same key', () => {
  const check = createRateLimiter({ windowMs: 60000, max: 2 });
  assert.equal(check('ip'), true);
  assert.equal(check('ip'), true);
  assert.equal(check('ip'), false);
  assert.equal(check('other'), true);
});
