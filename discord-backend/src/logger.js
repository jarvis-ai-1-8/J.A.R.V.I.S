import { redact } from './redact.js';

export function createLogger({ level = 'info', sink, secrets = [] } = {}) {
  const thresholds = {
    debug: 10,
    info: 20,
    warn: 30,
    error: 40
  };

  function shouldLog(levelToCheck) {
    return thresholds[levelToCheck] >= thresholds[level];
  }

  function emit(level, message, fields = {}) {
    if (!shouldLog(level)) return;
    const entry = {
      timestamp: new Date().toISOString(),
      level,
      event: message,
      ...redact(fields, secrets)
    };
    if (sink) {
      sink(JSON.stringify(entry));
    }
  }

  return {
    debug(message, fields = {}) {
      emit('debug', message, fields);
    },
    info(message, fields = {}) {
      emit('info', message, fields);
    },
    warn(message, fields = {}) {
      emit('warn', message, fields);
    },
    error(message, fields = {}) {
      emit('error', message, fields);
    }
  };
}
