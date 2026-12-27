import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buildJarvisCommandData } from '../src/discord/commands.js';

test('buildJarvisCommandData creates the jarvis slash command with status and ask subcommands', () => {
  const commands = buildJarvisCommandData();
  assert.equal(commands.length, 1);
  const command = commands[0];
  assert.equal(command.name, 'jarvis');
  assert.equal(command.type, 1);
  assert.equal(command.dm_permission, false);
  assert.deepEqual(command.options.map((option) => option.name), ['status', 'ask']);
  assert.equal(command.options[0].type, 1);
  assert.equal(command.options[1].type, 1);
  assert.equal(command.options[1].options[0].name, 'message');
  assert.equal(command.options[1].options[0].type, 3);
  assert.equal(command.options[1].options[0].required, true);
  assert.equal(command.options[1].options[0].max_length, 1000);
});
