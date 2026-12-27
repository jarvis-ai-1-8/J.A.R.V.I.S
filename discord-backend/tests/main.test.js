import { test } from 'node:test';
import assert from 'node:assert/strict';
import { main } from '../src/main.js';

test('main rejects missing configuration', async () => {
  const result = await main({ env: {} });
  assert.equal(result.ok, false);
  assert.equal(result.exitCode, 1);
  assert.ok(result.errors.length > 0);
});
