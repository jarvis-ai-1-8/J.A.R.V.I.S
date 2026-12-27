import fs from 'node:fs/promises';
import path from 'node:path';
import crypto from 'node:crypto';

const DEFAULT_DIRECTORY = path.join(process.cwd(), 'data');
const PAIRING_TTL_MS = 5 * 60 * 1000;
const COMMAND_TTL_MS = 10 * 60 * 1000;
const MAX_COMMAND_BYTES = 65536;

function sha256Hex(value) {
  return crypto.createHash('sha256').update(value).digest('hex');
}

export class BridgeStore {
  constructor({ directory = DEFAULT_DIRECTORY } = {}) {
    this.directory = directory;
    this.devices = new Map();
    this.pairingCodes = new Map();
    this.queue = new Map();
    this.load();
  }

  async load() {
    try {
      const raw = await fs.readFile(path.join(this.directory, 'bridge-state.json'), 'utf8');
      if (!raw.trim()) return;
      const parsed = JSON.parse(raw);
      this.devices = new Map(Object.entries(parsed.devices || {}));
      this.pairingCodes = new Map(Object.entries(parsed.pairingCodes || {}));
      this.queue = new Map(Object.entries(parsed.queue || {}));
    } catch {
      // No state yet.
    }
  }

  async save() {
    await fs.mkdir(this.directory, { mode: 0o700 });
    const tempPath = path.join(this.directory, `.bridge-state-${process.pid}-${Date.now()}.tmp`);
    await fs.writeFile(tempPath, this.toJSON(), { mode: 0o600 });
    await fs.rename(tempPath, path.join(this.directory, 'bridge-state.json'));
  }

  toJSON() {
    const devices = {};
    for (const [id, device] of this.devices) {
      devices[id] = {
        deviceId: device.deviceId,
        secretHash: device.secretHash,
        online: Boolean(device.online),
        revoked: Boolean(device.revoked),
        createdAt: device.createdAt
      };
    }
    const pairingCodes = {};
    for (const [code, record] of this.pairingCodes) {
      pairingCodes[code] = {
        code: record.code,
        deviceId: record.deviceId ?? null,
        expiresAt: record.expiresAt,
        used: Boolean(record.used)
      };
    }
    const queue = {};
    for (const [requestId, entry] of this.queue) {
      queue[requestId] = {
        requestId: entry.requestId,
        deviceId: entry.deviceId,
        command: entry.command,
        createdAt: entry.createdAt,
        expiresAt: entry.expiresAt,
        status: entry.status,
        response: entry.response ?? null
      };
    }
    return JSON.stringify({
      version: 1,
      devices,
      pairingCodes,
      queue
    });
  }

  createPairingCode() {
    const code = crypto.randomBytes(8).toString('base64url');
    const expiresAt = Date.now() + PAIRING_TTL_MS;
    this.pairingCodes.set(code, {
      code,
      deviceId: null,
      expiresAt,
      used: false
    });
    return { pairingCode: code, expiresAt };
  }

  redeemPairingCode(code) {
    const record = this.pairingCodes.get(code);
    if (!record || record.used || record.expiresAt < Date.now()) return null;
    record.used = true;
    const deviceId = crypto.randomUUID();
    const deviceSecret = crypto.randomBytes(32).toString('hex');
    this.devices.set(deviceId, {
      deviceId,
      secret: deviceSecret,
      secretHash: sha256Hex(deviceSecret),
      online: false,
      revoked: false,
      createdAt: Date.now()
    });
    return { deviceId, deviceSecret };
  }

  addDevice({ deviceId, secret }) {
    this.devices.set(deviceId, {
      deviceId,
      secret,
      secretHash: sha256Hex(secret),
      online: false,
      revoked: false,
      createdAt: Date.now()
    });
  }

  getDevice(deviceId) {
    return this.devices.get(deviceId) ?? null;
  }

  revokeDevice(deviceId) {
    const device = this.devices.get(deviceId);
    if (device) device.revoked = true;
  }

  addCommand({ requestId, deviceId, command }) {
    if (typeof requestId !== 'string' || requestId.trim() === '') {
      throw new Error('requestId is required');
    }
    if (!command || typeof command !== 'object' || Array.isArray(command)) {
      throw new Error('command must be an object');
    }
    if (typeof deviceId !== 'string' || deviceId.trim() === '') {
      throw new Error('deviceId is required');
    }
    if (this.queue.has(requestId)) throw new Error(`Duplicate request id: ${requestId}`);
    const commandJson = JSON.stringify(command);
    if (Buffer.byteLength(commandJson, 'utf8') > MAX_COMMAND_BYTES) {
      throw new Error('Command payload exceeds maximum size');
    }
    const now = Date.now();
    this.queue.set(requestId, {
      requestId,
      deviceId,
      command,
      createdAt: now,
      expiresAt: now + COMMAND_TTL_MS,
      status: 'pending',
      response: null
    });
  }

  getCommandsForDevice(deviceId) {
    const now = Date.now();
    return Array.from(this.queue.values())
      .filter((entry) => entry.deviceId === deviceId)
      .filter((entry) => entry.status === 'pending')
      .filter((entry) => entry.expiresAt > now)
      .sort((a, b) => a.createdAt - b.createdAt);
  }

  ackCommand(requestId) {
    const entry = this.queue.get(requestId);
    if (!entry) return false;
    entry.status = 'acked';
    return true;
  }

  setResponse(requestId, response) {
    const entry = this.queue.get(requestId);
    if (!entry) throw new Error(`Unknown request id: ${requestId}`);
    entry.response = response;
  }

  getCommand(requestId) {
    return this.queue.get(requestId) ?? null;
  }

  isOnline() {
    for (const device of this.devices.values()) {
      if (!device.revoked && device.online) return true;
    }
    return false;
  }

  getResponse(requestId) {
    const entry = this.queue.get(requestId);
    return entry?.response ?? null;
  }

  cleanup() {
    const now = Date.now();
    for (const [code, record] of this.pairingCodes) {
      if (record.used || record.expiresAt < now) this.pairingCodes.delete(code);
    }
    for (const [requestId, entry] of this.queue) {
      if (entry.expiresAt < now) this.queue.delete(requestId);
    }
  }
}
