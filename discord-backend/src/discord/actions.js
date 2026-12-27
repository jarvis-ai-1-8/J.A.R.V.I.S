const MAX_TEXT = 2000;
const MAX_READ = 20;

function ok(message, data = {}) {
  return { ok: true, message, data };
}
function fail(message, data = {}) {
  return { ok: false, message, data };
}

function asText(value, max = MAX_TEXT) {
  if (typeof value !== 'string') return '';
  return value.trim().slice(0, max);
}

function channelTypeName(type) {
  // discord.js channel type numbers (v14): 0=GuildText,2=GuildVoice,4=GuildCategory,5=GuildAnnouncement,...
  const map = { 0: 'text', 2: 'voice', 4: 'category', 5: 'announcement', 10: 'thread', 11: 'thread', 12: 'thread', 13: 'stage', 15: 'forum' };
  return map[type] || String(type);
}

async function requireGuild(client, guildId) {
  if (!guildId) return { error: fail('guildId is required.') };
  const guild = await client.guilds.fetch(guildId).catch(() => null);
  if (!guild) return { error: fail('Guild not found or bot is not a member. Invite the bot to that server first.') };
  return { guild };
}

async function requireTextChannel(client, channelId) {
  if (!channelId) return { error: fail('channelId is required.') };
  const channel = await client.channels.fetch(channelId).catch(() => null);
  if (!channel) return { error: fail('Channel not found or bot lacks access.') };
  if (!channel.isTextBased || !channel.isTextBased()) return { error: fail('Channel is not a text channel.') };
  return { channel };
}

export function createDiscordActionExecutor({ client, logger }) {
  return async function execute(command) {
    const action = asText(command?.action, 100);
    const payload = (command?.payload && typeof command.payload === 'object' && !Array.isArray(command.payload)) ? command.payload : {};
    try {
      switch (action) {
        case 'status': {
          return ok('Bot status.', {
            connected: Boolean(client?.isReady?.()),
            user: client?.user ? { id: client.user.id, username: client.user.username } : null
          });
        }
        case 'list_guilds': {
          const guilds = await client.guilds.fetch();
          const items = [];
          for (const [id, g] of guilds) items.push({ id, name: g.name });
          return ok(`Found ${items.length} accessible server(s).`, { guilds: items });
        }
        case 'list_channels': {
          const guildId = asText(payload.guildId, 100);
          const { guild, error } = await requireGuild(client, guildId);
          if (error) return error;
          const channels = await guild.channels.fetch();
          const items = [];
          for (const [id, ch] of channels) {
            if (!ch) continue;
            items.push({ id, name: ch.name, type: channelTypeName(ch.type), guildId });
          }
          return ok(`Found ${items.length} channel(s).`, { channels: items });
        }
        case 'send_message': {
          const channelId = asText(payload.channelId, 100);
          const content = asText(payload.message, MAX_TEXT);
          if (!content) return fail('Message cannot be empty.');
          const { channel, error } = await requireTextChannel(client, channelId);
          if (error) return error;
          const perms = channel.permissionsFor?.(client.user?.id);
          if (perms && !perms.has('SendMessages')) return fail('Bot lacks Send Messages permission in that channel.');
          const sent = await channel.send({ content });
          return ok('Message sent.', { messageId: sent.id, channelId });
        }
        case 'read_messages': {
          const channelId = asText(payload.channelId, 100);
          const limit = Math.max(1, Math.min(MAX_READ, Number(payload.limit || 10)));
          const { channel, error } = await requireTextChannel(client, channelId);
          if (error) return error;
          const perms = channel.permissionsFor?.(client.user?.id);
          if (perms && !perms.has('ReadMessageHistory')) return fail('Bot lacks Read Message History permission in that channel.');
          const msgs = await channel.messages.fetch({ limit });
          const items = [];
          for (const [, m] of msgs) {
            items.push({
              id: m.id,
              channelId,
              author: m.author?.username || 'unknown',
              content: asText(m.content || '', 500),
              timestamp: m.createdAt?.toISOString?.() || null
            });
          }
          return ok(`Read ${items.length} message(s).`, { messages: items.reverse() });
        }
        case 'reply_message': {
          const channelId = asText(payload.channelId, 100);
          const messageId = asText(payload.messageId, 100);
          const content = asText(payload.message, MAX_TEXT);
          if (!messageId) return fail('messageId is required.');
          if (!content) return fail('Reply message cannot be empty.');
          const { channel, error } = await requireTextChannel(client, channelId);
          if (error) return error;
          const perms = channel.permissionsFor?.(client.user?.id);
          if (perms && !perms.has('SendMessages')) return fail('Bot lacks Send Messages permission in that channel.');
          const target = await channel.messages.fetch(messageId).catch(() => null);
          if (!target) return fail('Target message not found (it may have been deleted).');
          const sent = await target.reply({ content });
          return ok('Reply sent.', { messageId: sent.id, channelId });
        }
        case 'add_reaction': {
          const channelId = asText(payload.channelId, 100);
          const messageId = asText(payload.messageId, 100);
          const emoji = asText(payload.emoji, 64);
          if (!messageId) return fail('messageId is required.');
          if (!emoji) return fail('emoji is required.');
          const { channel, error } = await requireTextChannel(client, channelId);
          if (error) return error;
          const perms = channel.permissionsFor?.(client.user?.id);
          if (perms && !perms.has('AddReactions')) return fail('Bot lacks Add Reactions permission in that channel.');
          const target = await channel.messages.fetch(messageId).catch(() => null);
          if (!target) return fail('Target message not found (it may have been deleted).');
          await target.react(emoji);
          return ok('Reaction added.', { messageId, channelId, emoji });
        }
        case 'remove_reaction': {
          const channelId = asText(payload.channelId, 100);
          const messageId = asText(payload.messageId, 100);
          const emoji = asText(payload.emoji, 64);
          if (!messageId) return fail('messageId is required.');
          if (!emoji) return fail('emoji is required.');
          const { channel, error } = await requireTextChannel(client, channelId);
          if (error) return error;
          const target = await channel.messages.fetch(messageId).catch(() => null);
          if (!target) return fail('Target message not found (it may have been deleted).');
          const reaction = target.reactions.cache.get(emoji) || target.reactions.cache.find((r) => r.emoji?.name === emoji || r.emoji?.toString() === emoji);
          if (!reaction) return fail('Reaction not found on message.');
          await reaction.users.remove(client.user.id);
          return ok('Reaction removed.', { messageId, channelId, emoji });
        }
        case 'join_voice':
        case 'move_voice':
        case 'leave_voice':
        case 'voice_status': {
          return fail(
            'Discord voice channel control is not available in this backend build: @discordjs/voice (and DAVE-compatible voice dependencies) are not installed/configured. No bot token or voice connection is used on-device. Install/configure supported voice dependencies and verify DAVE E2EE before enabling.',
            { action, supported: false, reason: 'VOICE_DEPENDENCIES_MISSING' }
          );
        }
        default:
          return fail(`Unsupported Discord bot action: ${action}`);
      }
    } catch (err) {
      const msg = err?.message ? String(err.message) : 'Discord bot action failed.';
      logger?.warn?.('discord:actionFailed', { action, message: msg });
      // Do not leak tokens; discord.js errors shouldn't contain token but sanitize anyway.
      if (/token/i.test(msg)) return fail('Discord bot action failed.');
      return fail(`Discord bot action failed: ${msg}`);
    }
  };
}
