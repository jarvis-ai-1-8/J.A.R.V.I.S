import { test } from 'node:test';
import assert from 'node:assert/strict';
import { isAuthorizedUser, isAuthorizedGuild, isAuthorizedInteraction } from '../src/security/allowlist.js';

const ownerId = '123456789012345678';
const guildId = '123456789012345680';

test('isAuthorizedUser accepts owner and rejects bots', () => {
  assert.equal(isAuthorizedUser({ id: ownerId, bot: false }, [ownerId]), true);
  assert.equal(isAuthorizedUser({ id: ownerId, bot: true }, [ownerId]), false);
  assert.equal(isAuthorizedUser({ id: '999999999999999999', bot: false }, [ownerId]), false);
});

test('isAuthorizedGuild accepts allowed guild and rejects others', () => {
  assert.equal(isAuthorizedGuild(guildId, [guildId]), true);
  assert.equal(isAuthorizedGuild('999999999999999999', [guildId]), false);
  assert.equal(isAuthorizedGuild(null, [guildId]), false);
});

test('isAuthorizedInteraction rejects unauthorized users, bots, DMs, and wrong guilds', () => {
  const base = {
    isChatInputCommand: () => true,
    user: { id: ownerId, bot: false },
    guildId
  };
  assert.equal(isAuthorizedInteraction(base, { ownerIds: [ownerId], allowedGuildIds: [guildId] }), true);

  assert.equal(isAuthorizedInteraction({ ...base, user: { id: '999999999999999999', bot: false } }, { ownerIds: [ownerId], allowedGuildIds: [guildId] }), false);
  assert.equal(isAuthorizedInteraction({ ...base, user: { id: ownerId, bot: true } }, { ownerIds: [ownerId], allowedGuildIds: [guildId] }), false);
  assert.equal(isAuthorizedInteraction({ ...base, guildId: null }, { ownerIds: [ownerId], allowedGuildIds: [guildId] }), false);
  assert.equal(isAuthorizedInteraction({ ...base, guildId: '999999999999999999' }, { ownerIds: [ownerId], allowedGuildIds: [guildId] }), false);
});
