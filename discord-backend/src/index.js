import { pathToFileURL } from 'node:url';
import { main } from './main.js';

export async function run({ env = process.env } = {}) {
  const result = await main({ env });
  if (!result.ok) {
    process.exitCode = 1;
    return;
  }

  let shuttingDown = false;
  const shutdown = async () => {
    if (shuttingDown) return;
    shuttingDown = true;
    try {
      await result.close();
    } catch {
      // Ignore secondary shutdown errors.
    }
    process.exitCode = 0;
  };

  process.on('SIGINT', () => {
    void shutdown();
  });
  process.on('SIGTERM', () => {
    void shutdown();
  });
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;
if (isMain) {
  run().catch((error) => {
    console.error('Fatal startup error:', error);
    process.exitCode = 1;
  });
}
