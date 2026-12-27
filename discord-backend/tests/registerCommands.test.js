import assert from 'node:assert/strict';
import { test } from 'node:test';
import { registerGuildCommands } from '../src/discord/registerCommands.js';
import { buildJarvisCommandData } from '../src/discord/commands.js';

test('registerGuildCommands registers the jarvis commands for each allowed guild', async () => {
  const calls = [];
  const fakeClient = {
    application: {
      commands: {
        set: async (commands, guildId) => {
          calls.push({ commands, guildId });
          return [];
        }
      }
    }
  };
  const logger = {
    info() {},
    warn() {},
    error() {},
    debug() {}
  };

  await registerGuildCommands(fakeClient, ['123456789012345680'], buildJarvisCommandData(), logger);

  assert.equal(calls.length, 1);
  assert.equal(calls[0].guildId, '123456789012345680');
  assert.equal(calls[0].commands.length, 1);
  assert.equal(calls[0].commands[0].name, 'jarvis');
});
