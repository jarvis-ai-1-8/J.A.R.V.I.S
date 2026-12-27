import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createInteractionHandler } from '../src/discord/interactions.js';

const ownerId = '123456789012345678';
const guildId = '123456789012345680';

function makeInteraction({ subcommand, userId = ownerId, bot = false, guild = guildId } = {}) {
  const interaction = {
    isChatInputCommand: () => true,
    user: { id: userId, bot },
    guildId: guild,
    options: {
      getSubcommand: () => subcommand
    },
    reply: async (payload) => {
      interaction.lastReply = payload;
    }
  };
  return interaction;
}

test('status command replies with gateway state and Android NOT CONNECTED', async () => {
  const handler = createInteractionHandler({
    ownerIds: [ownerId],
    allowedGuildIds: [guildId],
    logger: { warn() {}, info() {}, error() {} },
    getBotStatus: () => ({ connected: true })
  });
  const interaction = makeInteraction({ subcommand: 'status' });
  await handler.handle(interaction);
  assert.ok(interaction.lastReply);
  assert.match(interaction.lastReply.content, /Bot gateway: Online/);
  assert.match(interaction.lastReply.content, /Android JARVIS: NOT CONNECTED/);
});

test('ask command replies with NOT CONNECTED', async () => {
  const handler = createInteractionHandler({
    ownerIds: [ownerId],
    allowedGuildIds: [guildId],
    logger: { warn() {}, info() {}, error() {} },
    getBotStatus: () => ({ connected: false })
  });
  const interaction = makeInteraction({ subcommand: 'ask' });
  await handler.handle(interaction);
  assert.ok(interaction.lastReply);
  assert.match(interaction.lastReply.content, /NOT CONNECTED/);
});

test('unauthorized user interaction is ignored', async () => {
  const handler = createInteractionHandler({
    ownerIds: [ownerId],
    allowedGuildIds: [guildId],
    logger: { warn() {}, info() {}, error() {} },
    getBotStatus: () => ({ connected: false })
  });
  const interaction = makeInteraction({ subcommand: 'status', userId: '999999999999999999' });
  await handler.handle(interaction);
  assert.equal(interaction.lastReply, undefined);
});

test('status reflects android online when getAndroidStatus says so', async () => {
  const handler = createInteractionHandler({
    ownerIds: [ownerId],
    allowedGuildIds: [guildId],
    logger: { warn() {}, info() {}, error() {} },
    getBotStatus: () => ({ connected: true }),
    getAndroidStatus: () => true
  });
  const interaction = makeInteraction({ subcommand: 'status' });
  await handler.handle(interaction);
  assert.ok(interaction.lastReply);
  assert.match(interaction.lastReply.content, /Bot gateway: Online/);
  assert.match(interaction.lastReply.content, /Android JARVIS: Online/);
});
