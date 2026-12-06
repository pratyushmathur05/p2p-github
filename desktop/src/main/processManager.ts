import { spawn, execFile, type ChildProcess, type SpawnOptions } from 'node:child_process';
import { EventEmitter } from 'node:events';
import fs from 'node:fs';
import path from 'node:path';
import type { DesktopConfig, LogEntry, NodeRuntimeStatus, StatusSnapshot } from '../shared/types';
import {
  buildBackendJavaArgs,
  buildP2PNodeArgs,
  type RuntimePaths,
} from './processArgs';

export interface ManagedProcess {
  pid?: number;
  stdout: EventEmitter | null;
  stderr: EventEmitter | null;
  exitCode: number | null;
  killed: boolean;
  kill: (signal?: NodeJS.Signals | number) => boolean;
  on: (event: 'exit' | 'error', listener: (...args: any[]) => void) => unknown;
  once: (event: 'exit' | 'error', listener: (...args: any[]) => void) => unknown;
}

export type SpawnFn = (
  command: string,
  args: string[],
  options: SpawnOptions
) => ManagedProcess;

export type HttpCheckFn = (url: string) => Promise<boolean>;
export type KillTreeFn = (pid: number) => Promise<void>;

export interface ProcessManagerOptions {
  maxLogLines?: number;
  readinessTimeoutMs?: number;
  readinessPollMs?: number;
  stopTimeoutMs?: number;
  spawnFn?: SpawnFn;
  httpCheckFn?: HttpCheckFn;
  killTreeFn?: KillTreeFn;
  mkdirFn?: (dir: string) => void;
  platform?: NodeJS.Platform;
}

export const defaultSpawnFn: SpawnFn = (command, args, options) =>
  spawn(command, args, options) as unknown as ChildProcess;

export const defaultHttpCheckFn: HttpCheckFn = async (url: string) => {
  try {
    const res = await fetch(url);
    return res.ok;
  } catch {
    return false;
  }
};

export function createDefaultKillTreeFn(platform: NodeJS.Platform = process.platform): KillTreeFn {
  return (pid: number) =>
    new Promise((resolve) => {
      if (platform === 'win32') {
        execFile('taskkill', ['/PID', String(pid), '/T', '/F'], () => resolve());
      } else {
        try {
          process.kill(pid, 'SIGKILL');
        } catch {
          // Process already exited.
        }
        resolve();
      }
    });
}

export class ProcessManager extends EventEmitter {
  private readonly maxLogLines: number;
  private readonly readinessTimeoutMs: number;
  private readonly readinessPollMs: number;
  private readonly stopTimeoutMs: number;
  private readonly spawnFn: SpawnFn;
  private readonly httpCheckFn: HttpCheckFn;
  private readonly killTreeFn: KillTreeFn;
  private readonly mkdirFn: (dir: string) => void;

  private status: NodeRuntimeStatus = 'STOPPED';
  private lastError: string | null = null;
  private backendUrl: string | null = null;
  private p2pProc: ManagedProcess | null = null;
  private backendProc: ManagedProcess | null = null;
  private stopping = false;
  private logs: LogEntry[] = [];

  constructor(options: ProcessManagerOptions = {}) {
    super();
    this.maxLogLines = options.maxLogLines ?? 500;
    this.readinessTimeoutMs = options.readinessTimeoutMs ?? 45000;
    this.readinessPollMs = options.readinessPollMs ?? 400;
    this.stopTimeoutMs = options.stopTimeoutMs ?? 4000;
    this.spawnFn = options.spawnFn ?? defaultSpawnFn;
    this.httpCheckFn = options.httpCheckFn ?? defaultHttpCheckFn;
    this.killTreeFn =
      options.killTreeFn ?? createDefaultKillTreeFn(options.platform ?? process.platform);
    this.mkdirFn = options.mkdirFn ?? ((dir: string) => fs.mkdirSync(dir, { recursive: true }));
  }

  getStatus(): StatusSnapshot {
    return {
      status: this.status,
      error: this.lastError,
      backendUrl: this.backendUrl,
    };
  }

  getLogs(): LogEntry[] {
    return [...this.logs];
  }

  async start(config: DesktopConfig, paths: RuntimePaths): Promise<StatusSnapshot> {
    if (this.status === 'STARTING' || this.status === 'RUNNING') {
      return this.getStatus();
    }

    this.stopping = false;
    this.setState('STARTING', null, null);
    this.mkdirFn(config.dataDir);
    this.mkdirFn(path.join(config.dataDir, 'data'));
    this.mkdirFn(path.join(config.dataDir, 'repositories'));

    try {
      const p2pArgs = buildP2PNodeArgs(config, paths.p2pNodeBaseArgs);
      this.appendLog('desktop', `Starting p2p-node: ${paths.p2pNodeCommand} ${p2pArgs.join(' ')}`);
      this.p2pProc = this.spawnFn(paths.p2pNodeCommand, p2pArgs, {
        cwd: paths.p2pNodeCwd,
        stdio: ['ignore', 'pipe', 'pipe'],
      });
      this.wireProcessLogs('p2p-node', this.p2pProc);

      let earlyCrashMessage: string | null = null;
      this.p2pProc.on('exit', (code: number | null) => {
        if (!this.stopping && (this.status === 'STARTING' || this.status === 'RUNNING')) {
          earlyCrashMessage = `p2p-node exited unexpectedly (code ${code ?? 'null'})`;
          this.setState('ERROR', earlyCrashMessage, null);
        }
      });
      this.p2pProc.on('error', (err: Error) => {
        if (!this.stopping) {
          earlyCrashMessage = `p2p-node failed to start: ${err.message}`;
          this.setState('ERROR', earlyCrashMessage, null);
        }
      });

      const javaCmd = paths.javaCommand ?? 'java';
      const javaArgs = buildBackendJavaArgs(config, paths);
      this.appendLog('desktop', `Starting backend: ${javaCmd} ${javaArgs.join(' ')}`);
      this.backendProc = this.spawnFn(javaCmd, javaArgs, {
        stdio: ['ignore', 'pipe', 'pipe'],
      });
      this.wireProcessLogs('backend', this.backendProc);

      this.backendProc.on('exit', (code: number | null) => {
        if (!this.stopping && (this.status === 'STARTING' || this.status === 'RUNNING')) {
          earlyCrashMessage = `backend exited unexpectedly (code ${code ?? 'null'})`;
          this.setState('ERROR', earlyCrashMessage, null);
        }
      });
      this.backendProc.on('error', (err: NodeJS.ErrnoException) => {
        if (!this.stopping) {
          if (err.code === 'ENOENT' || err.message.includes('ENOENT')) {
            earlyCrashMessage =
              'Java 17+ is required to run PeerForge Desktop, but "java" was not found in PATH or JAVA_HOME.';
          } else {
            earlyCrashMessage = `backend failed to start: ${err.message}`;
          }
          this.setState('ERROR', earlyCrashMessage, null);
        }
      });

      const targetUrl = `http://127.0.0.1:${config.backendPort}`;
      const readinessUrl = `${targetUrl}/login`;
      const deadline = Date.now() + this.readinessTimeoutMs;

      while (Date.now() < deadline) {
        if (earlyCrashMessage) {
          throw new Error(earlyCrashMessage);
        }
        if (await this.httpCheckFn(readinessUrl)) {
          this.setState('RUNNING', null, targetUrl);
          this.appendLog('desktop', `PeerForge ready at ${targetUrl}`);
          return this.getStatus();
        }
        await new Promise((r) => setTimeout(r, this.readinessPollMs));
      }

      throw new Error(`Backend did not become ready within ${this.readinessTimeoutMs}ms`);
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Failed to start PeerForge';
      await this.cleanupProcesses();
      this.setState('ERROR', msg, null);
      return this.getStatus();
    }
  }

  async stop(): Promise<StatusSnapshot> {
    this.stopping = true;
    await this.cleanupProcesses();
    this.setState('STOPPED', null, null);
    this.appendLog('desktop', 'PeerForge stopped.');
    return this.getStatus();
  }

  private async cleanupProcesses(): Promise<void> {
    await Promise.all([
      this.terminateProcess(this.backendProc, 'backend'),
      this.terminateProcess(this.p2pProc, 'p2p-node'),
    ]);
    this.backendProc = null;
    this.p2pProc = null;
  }

  private async terminateProcess(
    proc: ManagedProcess | null,
    label: string
  ): Promise<void> {
    if (!proc || proc.exitCode !== null) {
      return;
    }

    await new Promise<void>((resolve) => {
      let settled = false;
      let timer: ReturnType<typeof setTimeout> | undefined;
      const finish = () => {
        if (!settled) {
          settled = true;
          if (timer !== undefined) {
            clearTimeout(timer);
          }
          resolve();
        }
      };

      timer = setTimeout(() => {
        this.appendLog('desktop', `${label} did not exit gracefully; forcing termination`);
        if (proc.pid !== undefined) {
          void this.killTreeFn(proc.pid).finally(finish);
        } else {
          finish();
        }
      }, this.stopTimeoutMs);

      proc.once('exit', finish);
      try {
        proc.kill('SIGTERM');
      } catch {
        // Ignore kill error if process already exited.
      }
    });
  }

  private wireProcessLogs(source: 'p2p-node' | 'backend', proc: ManagedProcess): void {
    const attach = (stream: EventEmitter | null) => {
      if (!stream) return;
      let remainder = '';
      stream.on('data', (chunk: Buffer | string) => {
        const text = remainder + chunk.toString();
        const lines = text.split(/\r?\n/);
        remainder = lines.pop() ?? '';
        for (const line of lines) {
          if (line.trim().length > 0) {
            this.appendLog(source, line);
          }
        }
      });
    };
    attach(proc.stdout);
    attach(proc.stderr);
  }

  private appendLog(source: LogEntry['source'], line: string): void {
    const entry: LogEntry = {
      timestamp: new Date().toISOString(),
      source,
      line,
    };
    this.logs.push(entry);
    if (this.logs.length > this.maxLogLines) {
      this.logs.splice(0, this.logs.length - this.maxLogLines);
    }
    this.emit('log', entry);
  }

  private setState(
    status: NodeRuntimeStatus,
    error: string | null,
    backendUrl: string | null
  ): void {
    this.status = status;
    this.lastError = error;
    this.backendUrl = backendUrl;
    this.emit('status', this.getStatus());
  }
}
