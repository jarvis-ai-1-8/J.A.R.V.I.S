export async function registerGuildCommands(client, guildIds, commandData, logger) {
  if (!client.application || !client.application.commands) {
    throw new Error('Discord client is not ready; application commands are unavailable');
  }

  const results = await Promise.all(
    guildIds.map(async (guildId) => {
      try {
        await client.application.commands.set(commandData, guildId);
        return { guildId, ok: true };
      } catch (error) {
        return { guildId, ok: false, error: error?.message };
      }
    })
  );

  logger.info('discord:commandsRegistered', {
    guilds: results.map((result) => ({ id: result.guildId, ok: result.ok }))
  });

  return results;
}
