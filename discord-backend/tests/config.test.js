import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadConfig } from '../src/config.js';

const validEnv = {
  DISCORD_BOT_TOKEN: 'fake-token',
  DISCORD_OWNER_IDS: '123456789012345678,123456789012345679',
  DISCORD_ALLOWED_GUILD_IDS: '123456789012345680'
};

test('loadConfig rejects missing required configuration', () => {
  const result = loadConfig({});
  assert.equal(result.ok, false);
  assert.ok(result.errors.some((error) => error.includes('DISCORD_BOT_TOKEN is required')));
  assert.ok(result.errors.some((error) => error.includes('DISCORD_OWNER_IDS is required')));
  assert.ok(result.errors.some((error) => error.includes('DISCORD_ALLOWED_GUILD_IDS is required')));
});

test('loadConfig accepts valid configuration', () => {
  const result = loadConfig(validEnv);
  assert.equal(result.ok, true);
  assert.deepEqual(result.config.discordOwnerIds, ['123456789012345678', '123456789012345679']);
  assert.deepEqual(result.config.discordAllowedGuildIds, ['123456789012345680']);
  assert.equal(result.config.healthHost, '127.0.0.1');
  assert.equal(result.config.healthPort, 3000);
  assert.equal(result.config.healthPath, '/health');
});

test('loadConfig rejects invalid ids', () => {
  const result = loadConfig({
    ...validEnv,
    DISCORD_OWNER_IDS: 'not-an-id',
    DISCORD_ALLOWED_GUILD_IDS: '123456789012345680'
  });
  assert.equal(result.ok, false);
  assert.ok(result.errors.some((error) => error.includes('DISCORD_OWNER_IDS contains an invalid id')));
});

test('loadConfig requires matching TLS certificate and key', () => {
  const result = loadConfig({
    ...validEnv,
    HEALTH_TLS_CERT: '/tmp/cert.pem'
  });
  assert.equal(result.ok, false);
  assert.ok(result.errors.some((error) => error.includes('HEALTH_TLS_CERT and HEALTH_TLS_KEY must be set together')));
});

test('loadConfig rejects BRIDGE_TLS_CERT without BRIDGE_TLS_KEY', () => {
  const result = loadConfig({
    ...validEnv,
    BRIDGE_TLS_CERT: '/tmp/cert.pem'
  });
  assert.equal(result.ok, false);
  assert.ok(result.errors.some((error) => error.includes('BRIDGE_TLS_CERT and BRIDGE_TLS_KEY must be set together')));
});

test('loadConfig accepts matching BRIDGE_TLS_CERT and BRIDGE_TLS_KEY', () => {
  const result = loadConfig({
    ...validEnv,
    BRIDGE_TLS_CERT: '/tmp/cert.pem',
    BRIDGE_TLS_KEY: '/tmp/key.pem'
  });
  assert.equal(result.ok, true);
  assert.equal(result.config.bridgeTlsCert, '/tmp/cert.pem');
  assert.equal(result.config.bridgeTlsKey, '/tmp/key.pem');
});
