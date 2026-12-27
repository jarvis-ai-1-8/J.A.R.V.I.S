import { isAuthorizedInteraction } from '../security/allowlist.js';

export function createInteractionHandler({ ownerIds, allowedGuildIds, logger, getBotStatus, getAndroidStatus }) {
  return {
    async handle(interaction) {
      if (!interaction || !interaction.isChatInputCommand()) return;
      if (!isAuthorizedInteraction(interaction, { ownerIds, allowedGuildIds })) {
        logger.warn('discord:interactionIgnored', { reason: 'unauthorized' });
        return;
      }

      let subcommand;
      try {
        subcommand = interaction.options.getSubcommand();
      } catch {
        subcommand = null;
      }

      if (subcommand === 'status') {
        const status = getBotStatus ? getBotStatus() : {};
        const gatewayState = status.connected ? 'Online' : 'Offline';
        const androidConnected = typeof getAndroidStatus === 'function' ? Boolean(getAndroidStatus()) : false;
        const androidState = androidConnected ? 'Online' : 'NOT CONNECTED';
        const message = `JARVIS status\n- Bot gateway: ${gatewayState}\n- Android JARVIS: ${androidState}`;
        await interaction.reply({ content: message });
      } else if (subcommand === 'ask') {
        await interaction.reply({
          content: 'JARVIS Android is NOT CONNECTED. Ask is not available in this phase.'
        });
      } else {
        await interaction.reply({ content: 'Unknown command.' });
      }
    }
  };
}
