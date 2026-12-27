export function isAuthorizedUser(user, ownerIds) {
  if (!user || user.bot) return false;
  return ownerIds.includes(user.id);
}

export function isAuthorizedGuild(guildId, allowedGuildIds) {
  if (!guildId) return false;
  return allowedGuildIds.includes(guildId);
}

export function isAuthorizedInteraction(interaction, { ownerIds, allowedGuildIds }) {
  if (!interaction || !interaction.isChatInputCommand()) return false;
  if (interaction.user?.bot) return false;
  if (!isAuthorizedUser(interaction.user, ownerIds)) return false;
  // DMs are not allowed: commands are registered in specific guilds.
  if (!interaction.guildId) return false;
  return isAuthorizedGuild(interaction.guildId, allowedGuildIds);
}
