import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import {
  CONFIG_FILE_NAME,
  ConfigStore,
  defaultDesktopConfig,
  normalizeConfig,
  validatePort,
} from '../main/configStore';

const tempDirs: string[] = [];

function makeTempDir(): string {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'peerforge-cfg-test-'));
  tempDirs.push(dir);
  return dir;
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop()!;
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

describe('configStore', () => {
  it('returns defaults when config file is missing or corrupt', () => {
    const dir = makeTempDir();
    const home = makeTempDir();
    const store = new ConfigStore(dir, home);

    expect(store.getFilePath()).toBe(path.join(dir, CONFIG_FILE_NAME));
    expect(store.load()).toEqual(defaultDesktopConfig(home));

    fs.writeFileSync(store.getFilePath(), '{not-valid-json', 'utf8');
    expect(store.load()).toEqual(defaultDesktopConfig(home));
  });

  it('persists and reloads valid configuration updates', () => {
    const dir = makeTempDir();
    const home = makeTempDir();
    const store = new ConfigStore(dir, home);

    const saved = store.save({
      bootstrapMultiaddr: '  /ip4/1.2.3.4/tcp/4001/p2p/12D3KooWTest  ',
      listenPort: 4100,
      dhtMode: 'server',
      enableAutoRelay: false,
      enableHolePunching: false,
      reachability: 'public',
      backendPort: 8081,
      grpcPort: 9095,
      gitBackendPort: 9096,
      dataDir: path.join(dir, 'custom-data'),
    });

    expect(saved.bootstrapMultiaddr).toBe('/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWTest');
    expect(saved.listenPort).toBe(4100);
    expect(saved.dhtMode).toBe('server');
    expect(saved.enableAutoRelay).toBe(false);
    expect(saved.enableHolePunching).toBe(false);
    expect(saved.reachability).toBe('public');
    expect(store.load()).toEqual(saved);

    // Partial update preserves existing fields and ignores blank dataDir
    const updated = store.save({ dataDir: '   ', listenPort: 4200 });
    expect(updated.listenPort).toBe(4200);
    expect(updated.dataDir).toBe(path.join(dir, 'custom-data'));
  });

  it('validates ports, enums, and port distinctness', () => {
    expect(validatePort(8080, 'backendPort')).toBe(8080);
    expect(() => validatePort(0, 'listenPort')).toThrow(/between 1 and 65535/);
    expect(() => validatePort(70000, 'listenPort')).toThrow(/between 1 and 65535/);
    expect(() => validatePort(80.5, 'listenPort')).toThrow(/between 1 and 65535/);
    expect(() => validatePort('8080', 'listenPort')).toThrow(/between 1 and 65535/);

    expect(() =>
      normalizeConfig({ dhtMode: 'invalid' as unknown as 'auto' })
    ).toThrow(/dhtMode must be one of/);

    expect(() =>
      normalizeConfig({ reachability: 'invalid' as unknown as 'auto' })
    ).toThrow(/reachability must be one of/);

    expect(() =>
      normalizeConfig({ backendPort: 9090, grpcPort: 9090 })
    ).toThrow(/must be distinct/);

    expect(() =>
      normalizeConfig({ backendPort: 9091, gitBackendPort: 9091 })
    ).toThrow(/must be distinct/);

    expect(() =>
      normalizeConfig({ grpcPort: 9091, gitBackendPort: 9091 })
    ).toThrow(/must be distinct/);
  });
});
