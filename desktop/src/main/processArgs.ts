import fs from 'node:fs';
import path from 'node:path';
import type { DesktopConfig } from '../shared/types';

export interface RuntimePaths {
  p2pNodeCommand: string;
  p2pNodeBaseArgs: string[];
  p2pNodeCwd?: string;
  backendJarPath: string;
  uiDirPath: string;
  javaCommand?: string;
}

export interface ResolveJavaOptions {
  isPackaged?: boolean;
  resourcesPath?: string;
  env?: NodeJS.ProcessEnv;
  platform?: NodeJS.Platform;
  existsFn?: (p: string) => boolean;
}

export function resolveJavaCommand(options: ResolveJavaOptions = {}): string {
  const platform = options.platform ?? process.platform;
  const exists = options.existsFn ?? fs.existsSync;
  const env = options.env ?? process.env;
  const exeName = platform === 'win32' ? 'java.exe' : 'java';

  if (options.isPackaged && options.resourcesPath) {
    const bundledJava = path.join(options.resourcesPath, 'jre', 'bin', exeName);
    if (exists(bundledJava)) {
      return bundledJava;
    }
  }

  const javaHome = env.JAVA_HOME?.trim();
  if (javaHome) {
    const candidate = path.join(javaHome, 'bin', exeName);
    if (exists(candidate)) {
      return candidate;
    }
  }
  return 'java';
}

export interface ResolvePathsOptions {
  isPackaged: boolean;
  appPath: string;
  resourcesPath: string;
  platform?: NodeJS.Platform;
  existsFn?: (p: string) => boolean;
}

export function resolveRuntimePaths(opts: ResolvePathsOptions): RuntimePaths {
  const platform = opts.platform ?? process.platform;
  const exists = opts.existsFn ?? fs.existsSync;
  const p2pBinaryName = platform === 'win32' ? 'p2p-node.exe' : 'p2p-node';

  if (opts.isPackaged) {
    return {
      p2pNodeCommand: path.join(opts.resourcesPath, p2pBinaryName),
      p2pNodeBaseArgs: [],
      backendJarPath: path.join(opts.resourcesPath, 'peerforge-backend.jar'),
      uiDirPath: path.join(opts.resourcesPath, 'frontend-dist'),
      javaCommand: resolveJavaCommand({
        isPackaged: true,
        resourcesPath: opts.resourcesPath,
        platform,
        existsFn: exists,
      }),
    };
  }

  const workspaceRoot = path.resolve(opts.appPath, '..');
  const devBinPath = path.join(workspaceRoot, 'p2p-node', p2pBinaryName);
  const useCompiledP2p = exists(devBinPath);

  return {
    p2pNodeCommand: useCompiledP2p ? devBinPath : 'go',
    p2pNodeBaseArgs: useCompiledP2p ? [] : ['run', './cmd/node'],
    p2pNodeCwd: useCompiledP2p ? undefined : path.join(workspaceRoot, 'p2p-node'),
    backendJarPath: path.join(
      workspaceRoot,
      'backend',
      'target',
      'peerforge-backend-0.1.0-SNAPSHOT.jar'
    ),
    uiDirPath: path.join(workspaceRoot, 'frontend', 'dist'),
    javaCommand: resolveJavaCommand({
      isPackaged: false,
      platform,
      existsFn: exists,
    }),
  };
}

export function buildP2PNodeArgs(config: DesktopConfig, baseArgs: string[] = []): string[] {
  const args = [
    ...baseArgs,
    '--key-path',
    path.join(config.dataDir, 'node.key'),
    '--listen',
    `/ip4/0.0.0.0/tcp/${config.listenPort}`,
    '--dht-mode',
    config.dhtMode,
    `--enable-auto-relay=${config.enableAutoRelay}`,
    `--enable-hole-punching=${config.enableHolePunching}`,
    '--reachability',
    config.reachability,
    '--grpc-addr',
    `127.0.0.1:${config.grpcPort}`,
    '--git-backend-addr',
    `127.0.0.1:${config.gitBackendPort}`,
  ];

  if (config.bootstrapMultiaddr.trim().length > 0) {
    args.push('--bootstrap', config.bootstrapMultiaddr.trim());
  }

  return args;
}

export function buildBackendJavaArgs(
  config: DesktopConfig,
  paths: Pick<RuntimePaths, 'backendJarPath' | 'uiDirPath'>
): string[] {
  return [
    '-Xmx512m',
    '-jar',
    paths.backendJarPath,
    '--spring.profiles.active=desktop',
    `--server.port=${config.backendPort}`,
    `--peerforge.desktop.data-dir=${path.join(config.dataDir, 'data')}`,
    `--peerforge.storage.repositories-dir=${path.join(config.dataDir, 'repositories')}`,
    `--peerforge.desktop.ui-dir=${paths.uiDirPath}`,
    '--peerforge.p2p.enabled=true',
    `--peerforge.p2p.node-grpc-addr=127.0.0.1:${config.grpcPort}`,
    `--peerforge.p2p.git-backend-addr=127.0.0.1:${config.gitBackendPort}`,
  ];
}
