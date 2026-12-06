import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import type { DesktopConfig, DhtMode, ReachabilityMode } from '../shared/types';

export const CONFIG_FILE_NAME = 'desktop-config.json';

const VALID_DHT_MODES: readonly DhtMode[] = ['auto', 'client', 'server'];
const VALID_REACHABILITY: readonly ReachabilityMode[] = ['auto', 'public', 'private'];

export function defaultDesktopConfig(homeDir: string = os.homedir()): DesktopConfig {
  return {
    bootstrapMultiaddr: '',
    listenPort: 4001,
    dhtMode: 'auto',
    enableAutoRelay: true,
    enableHolePunching: true,
    reachability: 'auto',
    backendPort: 8080,
    grpcPort: 9090,
    gitBackendPort: 9091,
    dataDir: path.join(homeDir, '.peerforge'),
  };
}

export function validatePort(value: unknown, fieldName: string): number {
  if (typeof value !== 'number' || !Number.isInteger(value) || value < 1 || value > 65535) {
    throw new Error(`${fieldName} must be an integer between 1 and 65535`);
  }
  return value;
}

export function normalizeConfig(
  raw: Partial<DesktopConfig>,
  base: DesktopConfig = defaultDesktopConfig()
): DesktopConfig {
  const merged: DesktopConfig = {
    bootstrapMultiaddr:
      typeof raw.bootstrapMultiaddr === 'string'
        ? raw.bootstrapMultiaddr.trim()
        : base.bootstrapMultiaddr,
    listenPort:
      raw.listenPort !== undefined
        ? validatePort(raw.listenPort, 'listenPort')
        : base.listenPort,
    dhtMode:
      raw.dhtMode !== undefined ? raw.dhtMode : base.dhtMode,
    enableAutoRelay:
      typeof raw.enableAutoRelay === 'boolean' ? raw.enableAutoRelay : base.enableAutoRelay,
    enableHolePunching:
      typeof raw.enableHolePunching === 'boolean'
        ? raw.enableHolePunching
        : base.enableHolePunching,
    reachability:
      raw.reachability !== undefined ? raw.reachability : base.reachability,
    backendPort:
      raw.backendPort !== undefined
        ? validatePort(raw.backendPort, 'backendPort')
        : base.backendPort,
    grpcPort:
      raw.grpcPort !== undefined
        ? validatePort(raw.grpcPort, 'grpcPort')
        : base.grpcPort,
    gitBackendPort:
      raw.gitBackendPort !== undefined
        ? validatePort(raw.gitBackendPort, 'gitBackendPort')
        : base.gitBackendPort,
    dataDir:
      typeof raw.dataDir === 'string' && raw.dataDir.trim().length > 0
        ? raw.dataDir.trim()
        : base.dataDir,
  };

  if (!VALID_DHT_MODES.includes(merged.dhtMode)) {
    throw new Error(`dhtMode must be one of: ${VALID_DHT_MODES.join(', ')}`);
  }
  if (!VALID_REACHABILITY.includes(merged.reachability)) {
    throw new Error(`reachability must be one of: ${VALID_REACHABILITY.join(', ')}`);
  }
  if (
    merged.backendPort === merged.grpcPort ||
    merged.backendPort === merged.gitBackendPort ||
    merged.grpcPort === merged.gitBackendPort
  ) {
    throw new Error('backendPort, grpcPort, and gitBackendPort must be distinct');
  }

  return merged;
}

export class ConfigStore {
  private readonly filePath: string;
  private readonly defaults: DesktopConfig;

  constructor(appDataDir: string, homeDir: string = os.homedir()) {
    this.filePath = path.join(appDataDir, CONFIG_FILE_NAME);
    this.defaults = defaultDesktopConfig(homeDir);
  }

  getFilePath(): string {
    return this.filePath;
  }

  load(): DesktopConfig {
    if (!fs.existsSync(this.filePath)) {
      return { ...this.defaults };
    }
    try {
      const content = fs.readFileSync(this.filePath, 'utf8');
      const parsed = JSON.parse(content) as Partial<DesktopConfig>;
      return normalizeConfig(parsed, this.defaults);
    } catch {
      return { ...this.defaults };
    }
  }

  save(partial: Partial<DesktopConfig>): DesktopConfig {
    const current = this.load();
    const next = normalizeConfig(partial, current);
    fs.mkdirSync(path.dirname(this.filePath), { recursive: true });
    fs.writeFileSync(this.filePath, JSON.stringify(next, null, 2), 'utf8');
    return next;
  }
}
