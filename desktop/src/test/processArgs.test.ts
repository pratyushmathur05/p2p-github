import path from 'node:path';
import { describe, expect, it } from 'vitest';
import { defaultDesktopConfig } from '../main/configStore';
import {
  buildBackendJavaArgs,
  buildP2PNodeArgs,
  resolveJavaCommand,
  resolveRuntimePaths,
} from '../main/processArgs';

describe('processArgs', () => {
  it('resolves packaged runtime paths on Windows and Linux', () => {
    const winPaths = resolveRuntimePaths({
      isPackaged: true,
      appPath: '/app',
      resourcesPath: 'C:\\PeerForge\\resources',
      platform: 'win32',
      existsFn: () => true,
    });
    expect(winPaths.p2pNodeCommand).toBe(path.join('C:\\PeerForge\\resources', 'p2p-node.exe'));
    expect(winPaths.p2pNodeBaseArgs).toEqual([]);
    expect(winPaths.backendJarPath).toBe(
      path.join('C:\\PeerForge\\resources', 'peerforge-backend.jar')
    );
    expect(winPaths.uiDirPath).toBe(path.join('C:\\PeerForge\\resources', 'frontend-dist'));
    expect(winPaths.javaCommand).toBe(
      path.join('C:\\PeerForge\\resources', 'jre', 'bin', 'java.exe')
    );

    const linuxPaths = resolveRuntimePaths({
      isPackaged: true,
      appPath: '/app',
      resourcesPath: '/opt/peerforge/resources',
      platform: 'linux',
      existsFn: () => true,
    });
    expect(linuxPaths.p2pNodeCommand).toBe(path.join('/opt/peerforge/resources', 'p2p-node'));
    expect(linuxPaths.javaCommand).toBe(
      path.join('/opt/peerforge/resources', 'jre', 'bin', 'java')
    );

    // Packaged fallback to JAVA_HOME when bundled JRE is absent
    expect(
      resolveJavaCommand({
        isPackaged: true,
        resourcesPath: '/opt/peerforge/resources',
        env: { JAVA_HOME: '/opt/jdk-17' },
        platform: 'linux',
        existsFn: (p) => p === path.join('/opt/jdk-17', 'bin', 'java'),
      })
    ).toBe(path.join('/opt/jdk-17', 'bin', 'java'));

    expect(
      resolveJavaCommand({
        env: { JAVA_HOME: 'C:\\jdk-17' },
        platform: 'win32',
        existsFn: () => true,
      })
    ).toBe(path.join('C:\\jdk-17', 'bin', 'java.exe'));
    expect(resolveJavaCommand({ env: {}, platform: 'win32', existsFn: () => false })).toBe('java');
  });

  it('resolves dev paths using compiled binary when present or go run otherwise', () => {
    const workspaceRoot = path.resolve('workspace');
    const appPath = path.join(workspaceRoot, 'desktop');
    const withBin = resolveRuntimePaths({
      isPackaged: false,
      appPath,
      resourcesPath: '/res',
      platform: 'win32',
      existsFn: () => true,
    });
    expect(withBin.p2pNodeCommand).toBe(path.join(workspaceRoot, 'p2p-node', 'p2p-node.exe'));
    expect(withBin.p2pNodeBaseArgs).toEqual([]);
    expect(withBin.p2pNodeCwd).toBeUndefined();

    const withGoRun = resolveRuntimePaths({
      isPackaged: false,
      appPath,
      resourcesPath: '/res',
      platform: 'linux',
      existsFn: () => false,
    });
    expect(withGoRun.p2pNodeCommand).toBe('go');
    expect(withGoRun.p2pNodeBaseArgs).toEqual(['run', './cmd/node']);
    expect(withGoRun.p2pNodeCwd).toBe(path.join(workspaceRoot, 'p2p-node'));
    expect(withGoRun.backendJarPath).toBe(
      path.join(workspaceRoot, 'backend', 'target', 'peerforge-backend-0.1.0-SNAPSHOT.jar')
    );
    expect(withGoRun.uiDirPath).toBe(path.join(workspaceRoot, 'frontend', 'dist'));
  });

  it('builds exact p2p-node and backend Java CLI arguments', () => {
    const cfg = {
      ...defaultDesktopConfig('/home/alice'),
      bootstrapMultiaddr: '/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWSeed',
      listenPort: 4005,
      dhtMode: 'server' as const,
      enableAutoRelay: false,
      enableHolePunching: true,
      reachability: 'public' as const,
      backendPort: 8090,
      grpcPort: 19090,
      gitBackendPort: 19091,
    };

    const p2pArgs = buildP2PNodeArgs(cfg, ['run', './cmd/node']);
    expect(p2pArgs).toEqual([
      'run',
      './cmd/node',
      '--key-path',
      path.join('/home/alice', '.peerforge', 'node.key'),
      '--listen',
      '/ip4/0.0.0.0/tcp/4005',
      '--dht-mode',
      'server',
      '--enable-auto-relay=false',
      '--enable-hole-punching=true',
      '--reachability',
      'public',
      '--grpc-addr',
      '127.0.0.1:19090',
      '--git-backend-addr',
      '127.0.0.1:19091',
      '--bootstrap',
      '/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWSeed',
    ]);

    const noBootstrapArgs = buildP2PNodeArgs({ ...cfg, bootstrapMultiaddr: '   ' });
    expect(noBootstrapArgs).not.toContain('--bootstrap');

    const javaArgs = buildBackendJavaArgs(cfg, {
      backendJarPath: '/opt/peerforge-backend.jar',
      uiDirPath: '/opt/ui',
    });
    expect(javaArgs).toEqual([
      '-Xmx512m',
      '-jar',
      '/opt/peerforge-backend.jar',
      '--spring.profiles.active=desktop',
      '--server.port=8090',
      `--peerforge.desktop.data-dir=${path.join('/home/alice', '.peerforge', 'data')}`,
      `--peerforge.storage.repositories-dir=${path.join('/home/alice', '.peerforge', 'repositories')}`,
      '--peerforge.desktop.ui-dir=/opt/ui',
      '--peerforge.p2p.enabled=true',
      '--peerforge.p2p.node-grpc-addr=127.0.0.1:19090',
      '--peerforge.p2p.git-backend-addr=127.0.0.1:19091',
    ]);
  });
});
