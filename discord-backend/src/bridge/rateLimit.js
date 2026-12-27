export function createRateLimiter({ windowMs = 60 * 1000, max = 100 } = {}) {
  const hits = new Map();

  function check(key) {
    const now = Date.now();
    let entry = hits.get(key);
    if (!entry || now - entry.windowStart >= windowMs) {
      entry = { windowStart: now, count: 0 };
      hits.set(key, entry);
    }
    entry.count += 1;
    return entry.count <= max;
  }

  return check;
}
