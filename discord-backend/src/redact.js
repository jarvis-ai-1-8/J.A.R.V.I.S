const REDACTED = '[REDACTED]';
const SECRET_KEY_PATTERN = /(?:token|secret|password|authorization|cookie|credential|api[-_]?key|private)/i;
const DISCORD_TOKEN_PATTERN = /^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/;
const BEARER_PATTERN = /(Bearer\s+)[^\s]+/;

function redactString(value, secrets) {
  let out = value;
  for (const secret of secrets) {
    if (typeof secret === 'string' && secret.length > 0 && out.includes(secret)) {
      out = out.split(secret).join(REDACTED);
    }
  }
  if (DISCORD_TOKEN_PATTERN.test(out)) return REDACTED;
  return out.replace(BEARER_PATTERN, '$1' + REDACTED);
}

export function redact(value, secrets = []) {
  if (typeof value === 'string') {
    return redactString(value, secrets);
  }
  if (Array.isArray(value)) {
    return value.map((item) => redact(item, secrets));
  }
  if (value && typeof value === 'object') {
    const result = {};
    for (const [key, val] of Object.entries(value)) {
      if (SECRET_KEY_PATTERN.test(key)) {
        result[key] = REDACTED;
      } else {
        result[key] = redact(val, secrets);
      }
    }
    return result;
  }
  return value;
}
