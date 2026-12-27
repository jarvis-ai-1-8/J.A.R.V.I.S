import { Client, GatewayIntentBits } from 'discord.js';

export function createDiscordClient(config, logger) {
  const client = new Client({ intents: [GatewayIntentBits.Guilds] });
  const state = { ready: false, connected: false };

  client.on('ready', () => {
    state.ready = true;
    state.connected = true;
    logger.info('discord:ready', {
      allowedGuildIds: config.discordAllowedGuildIds
    });
  });

  client.on('shardDisconnect', () => {
    state.connected = false;
    logger.warn('discord:shardDisconnected', {});
  });

  client.on('shardReconnecting', () => {
    logger.warn('discord:shardReconnecting', {});
  });

  client.on('error', (error) => {
    logger.error('discord:error', {
      name: error?.name,
      message: error?.message
    });
  });

  return { client, state };
}
