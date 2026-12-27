const DISCORD_ID_PATTERN = /^\d{17,20}$/;

export function isDiscordId(value) {
  return typeof value === 'string' && DISCORD_ID_PATTERN.test(value.trim());
}

function parseIdList(value, name, errors) {
  if (value === undefined || value === null || String(value).trim() === '') {
    errors.push(`${name} is required`);
    return [];
  }
  const parts = String(value)
    .split(',')
    .map((part) => part.trim())
    .filter((part) => part.length > 0);
  if (parts.length === 0) {
    errors.push(`${name} must contain at least one id`);
    return [];
  }
  for (const part of parts) {
    if (!isDiscordId(part)) {
      errors.push(`${name} contains an invalid id: ${part}`);
    }
  }
  return parts;
}

export function loadConfig(env = process.env) {
  const errors = [];

  if (env.DISCORD_BOT_TOKEN === undefined || String(env.DISCORD_BOT_TOKEN).trim() === '') {
    errors.push('DISCORD_BOT_TOKEN is required');
  } else if (String(env.DISCORD_BOT_TOKEN).trim() === 'your-bot-token-here') {
    errors.push('DISCORD_BOT_TOKEN is a placeholder; set a real token');
  }

  const ownerIds = parseIdList(env.DISCORD_OWNER_IDS, 'DISCORD_OWNER_IDS', errors);
  const allowedGuildIds = parseIdList(env.DISCORD_ALLOWED_GUILD_IDS, 'DISCORD_ALLOWED_GUILD_IDS', errors);

  let logLevel = 'info';
  if (env.LOG_LEVEL !== undefined) {
    logLevel = String(env.LOG_LEVEL).trim().toLowerCase();
    if (!['debug', 'info', 'warn', 'error'].includes(logLevel)) {
      errors.push('LOG_LEVEL must be one of debug, info, warn, error');
      logLevel = 'info';
    }
  }

  let healthHost = '127.0.0.1';
  if (env.HEALTH_HOST !== undefined && String(env.HEALTH_HOST).trim() === '') {
    errors.push('HEALTH_HOST must not be empty');
  } else if (env.HEALTH_HOST !== undefined) {
    healthHost = String(env.HEALTH_HOST).trim();
  }

  let healthPort = 3000;
  if (env.HEALTH_PORT !== undefined) {
    const parsed = Number.parseInt(String(env.HEALTH_PORT), 10);
    if (!Number.isInteger(parsed) || parsed < 1 || parsed > 65535) {
      errors.push('HEALTH_PORT must be an integer between 1 and 65535');
    } else {
      healthPort = parsed;
    }
  }

  let healthPath = '/health';
  if (env.HEALTH_PATH !== undefined && String(env.HEALTH_PATH).trim() !== '') {
    healthPath = String(env.HEALTH_PATH).trim();
    if (!healthPath.startsWith('/')) {
      errors.push('HEALTH_PATH must start with "/"');
      healthPath = '/health';
    }
  }

  let healthTlsCert = null;
  let bridgeHost = '127.0.0.1';
  if (env.BRIDGE_HOST !== undefined && String(env.BRIDGE_HOST).trim() === '') {
    errors.push('BRIDGE_HOST must not be empty');
  } else if (env.BRIDGE_HOST !== undefined) {
    bridgeHost = String(env.BRIDGE_HOST).trim();
  }

  let bridgePort = 3001;
  if (env.BRIDGE_PORT !== undefined) {
    const parsed = Number.parseInt(String(env.BRIDGE_PORT), 10);
    if (!Number.isInteger(parsed) || parsed < 1 || parsed > 65535) {
      errors.push('BRIDGE_PORT must be an integer between 1 and 65535');
    } else {
      bridgePort = parsed;
    }
  }

  let bridgeTlsCert = null;
  let bridgeTlsKey = null;
  if (env.BRIDGE_TLS_CERT !== undefined || env.BRIDGE_TLS_KEY !== undefined) {
    if (env.BRIDGE_TLS_CERT === undefined || env.BRIDGE_TLS_KEY === undefined) {
      errors.push('BRIDGE_TLS_CERT and BRIDGE_TLS_KEY must be set together');
    } else {
      bridgeTlsCert = String(env.BRIDGE_TLS_CERT);
      bridgeTlsKey = String(env.BRIDGE_TLS_KEY);
      if (bridgeTlsCert.trim() === '' || bridgeTlsKey.trim() === '') {
        errors.push('BRIDGE_TLS_CERT and BRIDGE_TLS_KEY must not be empty');
      }
    }
  }

  let healthTlsKey = null;
  if (env.HEALTH_TLS_CERT !== undefined || env.HEALTH_TLS_KEY !== undefined) {
    if (env.HEALTH_TLS_CERT === undefined || env.HEALTH_TLS_KEY === undefined) {
      errors.push('HEALTH_TLS_CERT and HEALTH_TLS_KEY must be set together');
    } else {
      healthTlsCert = String(env.HEALTH_TLS_CERT);
      healthTlsKey = String(env.HEALTH_TLS_KEY);
      if (healthTlsCert.trim() === '' || healthTlsKey.trim() === '') {
        errors.push('HEALTH_TLS_CERT and HEALTH_TLS_KEY must not be empty');
      }
    }
  }

  if (errors.length > 0) {
    return { ok: false, config: null, errors };
  }

  return {
    ok: true,
    config: {
      discordBotToken: String(env.DISCORD_BOT_TOKEN).trim(),
      discordOwnerIds: ownerIds,
      discordAllowedGuildIds: allowedGuildIds,
      logLevel,
      healthHost,
      healthPort,
      healthPath,
      healthTlsCert: healthTlsCert ?? null,
      healthTlsKey: healthTlsKey ?? null,
      bridgeHost,
      bridgePort,
      bridgeTlsCert: bridgeTlsCert ?? null,
      bridgeTlsKey: bridgeTlsKey ?? null
    },
    errors: []
  };
}
