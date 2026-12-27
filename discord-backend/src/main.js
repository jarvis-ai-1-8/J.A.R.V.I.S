import { loadConfig } from './config.js';
import { createLogger } from './logger.js';
import { createDiscordClient } from './discord/client.js';
import { registerGuildCommands } from './discord/registerCommands.js';
import { buildJarvisCommandData } from './discord/commands.js';
import { createInteractionHandler } from './discord/interactions.js';
import { createHealthServer } from './health/server.js';
import { createBridgeServer } from './bridge/server.js';
import { BridgeStore } from './bridge/store.js';
import { createDiscordActionExecutor } from './discord/actions.js';

export async function main({ env = process.env } = {}) {
  const loaded = loadConfig(env);
  if (!loaded.ok) {
    return { ok: false, exitCode: 1, errors: loaded.errors };
  }

  const config = loaded.config;
  const logger = createLogger({
    level: config.logLevel,
    secrets: [config.discordBotToken]
  });

  const { client, state } = createDiscordClient(config, logger);

  const store = new BridgeStore();
  await store.load();

  const interactionHandler = createInteractionHandler({
    ownerIds: config.discordOwnerIds,
    allowedGuildIds: config.discordAllowedGuildIds,
    logger,
    getBotStatus: () => state,
    getAndroidStatus: () => store.isOnline()
  });

  client.on('interactionCreate', async (interaction) => {
    try {
      await interactionHandler.handle(interaction);
    } catch (error) {
      logger.error('discord:interactionError', {
        message: error?.message
      });
    }
  });

  const healthServer = createHealthServer({
    host: config.healthHost,
    port: config.healthPort,
    path: config.healthPath,
    getStatus: () => ({
      discord: { connected: state.connected },
      android: { connected: store.isOnline() }
    }),
    useTls: Boolean(config.healthTlsCert && config.healthTlsKey),
    tlsOptions: config.healthTlsCert && config.healthTlsKey
      ? { cert: config.healthTlsCert, key: config.healthTlsKey }
      : {}
  });

  let healthStarted = false;
  try {
    await healthServer.start();
    healthStarted = true;
  } catch (error) {
    logger.error('health:startFailed', {
      message: error?.message
    });
    return { ok: false, exitCode: 1 };
  }

  const registerCommands = async () => {
    try {
      await registerGuildCommands(
        client,
        config.discordAllowedGuildIds,
        buildJarvisCommandData(),
        logger
      );
    } catch (error) {
      logger.error('discord:commandRegistrationFailed', {
        message: error?.message
      });
    }
  };

  client.once('ready', () => {
    void registerCommands();
  });

  const executeCommand = createDiscordActionExecutor({ client, logger });
  const bridgeServer = await createBridgeServer({ store, logger, executeCommand }).start({
    host: config.bridgeHost,
    port: config.bridgePort,
    useTls: Boolean(config.bridgeTlsCert && config.bridgeTlsKey),
    tlsOptions: config.bridgeTlsCert && config.bridgeTlsKey
      ? { cert: config.bridgeTlsCert, key: config.bridgeTlsKey }
      : {}
  });

  try {
    await client.login(config.discordBotToken);
  } catch (error) {
    logger.error('discord:loginFailed', {
      message: error?.message
    });
    if (healthStarted) {
      await healthServer.stop();
    }
    if (bridgeServer && typeof bridgeServer.close === 'function') {
      await new Promise((resolve) => {
        bridgeServer.close(() => resolve());
        bridgeServer.closeAllConnections?.();
      });
    }
    return { ok: false, exitCode: 1 };
  }

  return {
    ok: true,
    client,
    healthServer,
    bridgeServer,
    store,
    state,
    logger,
    close: async () => {
      await store.save();
      await healthServer.stop();
      if (bridgeServer && typeof bridgeServer.close === 'function') {
        await new Promise((resolve) => {
          bridgeServer.close(() => resolve());
          bridgeServer.closeAllConnections?.();
        });
      }
      client.destroy();
    }
  };
}
