import http from 'node:http';
import https from 'node:https';
import tls from 'node:tls';

export function createHealthServer({ host, port, path, getStatus, useTls = false, tlsOptions = {} }) {
  function handle(req, res) {
    const requestPath = (req.url || '').split('?')[0];
    if (req.method === 'GET' && requestPath === path) {
      const status = typeof getStatus === 'function' ? getStatus() : {};
      const body = JSON.stringify({
        status: 'ok',
        service: 'jarvis-discord-backend',
        discord: {
          connected: Boolean(status.discord?.connected ?? false)
        },
        android: {
          connected: Boolean(status.android?.connected ?? false)
        }
      });
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(body);
      return;
    }
    res.writeHead(404, { 'Content-Type': 'text/plain' });
    res.end('Not Found');
  }

  let server = null;

  return {
    async start() {
      const transport = useTls ? https : http;
      const instance = transport.createServer(handle, useTls ? tlsOptions : undefined);
      await new Promise((resolve, reject) => {
        instance.once('error', reject);
        instance.listen(port, host, () => {
          instance.off('error', reject);
          resolve();
        });
      });
      server = instance;
      return server;
    },
    async stop() {
      if (!server || typeof server.close !== 'function') return;
      await new Promise((resolve) => {
        server.close(() => resolve());
        server.closeAllConnections?.();
      });
      server = null;
    }
  };
}
