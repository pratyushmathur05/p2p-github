import { EventEmitter } from 'node:events';
import { describe, expect, it, vi } from 'vitest';
import { defaultDesktopConfig } from '../main/configStore';
import type { RuntimePaths } from '../main/processArgs';
import {
  createDefaultKillTreeFn,
  defaultHttpCheckFn,
  ProcessManager,
  type ManagedProcess,
} from '../main/processManager';

class FakeProcess extends EventEmitter implements ManagedProcess {
  pid?: number;
  stdout: EventEmitter | null = new EventEmitter();
  stderr: EventEmitter | null = new EventEmitter();
  exitCode: number | null = null;
  killed = false;
  autoExitOnKill = true;
  throwOnKill = false;

  constructor(pid?: number) {
    super();
    this.pid = pid;
  }

  kill(): boolean {
    if (this.throwOnKill) {
      throw new Error('kill failed');
    }
    this.killed = true;
    if (this.autoExitOnKill) {
      this.exitCode = 0;
      this.emit('exit', 0);
    }
    return true;
  }
}

const TEST_PATHS: RuntimePaths = {
  p2pNodeCommand: 'p2p-node',
  p2pNodeBaseArgs: [],
  backendJarPath: 'backend.jar',
  uiDirPath: 'ui',
};

describe('ProcessManager', () => {
  it('starts p2p-node and backend, polls readiness, caps logs, and stops cleanly', async () => {
    const p2p = new FakeProcess(101);
    const backend = new FakeProcess(102);
    let checks = 0;

    const pm = new ProcessManager({
      maxLogLines: 5,
      readinessTimeoutMs: 1000,
      readinessPollMs: 5,
      stopTimeoutMs: 50,
      mkdirFn: vi.fn(),
      spawnFn: (cmd) => (cmd === 'p2p-node' ? p2p : backend),
      httpCheckFn: async () => {
        checks++;
        if (checks === 1) {
          p2p.stdout?.emit('data', 'Peer ID: 12D3KooW\n   \n');
          p2p.stderr?.emit('data', 'warn line 1\nwarn line 2\n');
          backend.stdout?.emit('data', 'Started Tomcat\nline 4\nline 5\nline 6\n');
          return false;
        }
        return true;
      },
      killTreeFn: vi.fn(async () => {}),
    });

    expect(pm.getStatus()).toEqual({ status: 'STOPPED', error: null, backendUrl: null });

    const cfg = defaultDesktopConfig('/tmp/home');
    const started = await pm.start(cfg, TEST_PATHS);
    expect(started).toEqual({
      status: 'RUNNING',
      error: null,
      backendUrl: 'http://127.0.0.1:8080',
    });

    // Duplicate start returns immediately without spawning again
    const dup = await pm.start(cfg, TEST_PATHS);
    expect(dup.status).toBe('RUNNING');

    // Ring buffer capped at maxLogLines=5
    expect(pm.getLogs()).toHaveLength(5);

    const stopped = await pm.stop();
    expect(stopped).toEqual({ status: 'STOPPED', error: null, backendUrl: null });
    expect(p2p.killed).toBe(true);
    expect(backend.killed).toBe(true);
  });

  it('handles p2p-node unexpected exit during startup and cleans up backend', async () => {
    const p2p = new FakeProcess(201);
    const backend = new FakeProcess(202);

    const pm = new ProcessManager({
      readinessTimeoutMs: 500,
      readinessPollMs: 10,
      stopTimeoutMs: 50,
      mkdirFn: vi.fn(),
      spawnFn: (cmd) => (cmd === 'p2p-node' ? p2p : backend),
      httpCheckFn: async () => {
        p2p.exitCode = 1;
        p2p.emit('exit', 1);
        return false;
      },
      killTreeFn: vi.fn(async () => {}),
    });

    const result = await pm.start(defaultDesktopConfig('/tmp/home'), TEST_PATHS);
    expect(result.status).toBe('ERROR');
    expect(result.error).toContain('p2p-node exited unexpectedly (code 1)');
    expect(backend.killed).toBe(true);
  });

  it('handles spawn error events on p2p-node and backend', async () => {
    const p2p = new FakeProcess(301);
    const backend = new FakeProcess(302);

    const pm = new ProcessManager({
      readinessTimeoutMs: 500,
      readinessPollMs: 10,
      stopTimeoutMs: 50,
      mkdirFn: vi.fn(),
      spawnFn: (cmd) => (cmd === 'p2p-node' ? p2p : backend),
      httpCheckFn: async () => {
        backend.emit('error', new Error('ENOENT java'));
        return false;
      },
      killTreeFn: vi.fn(async () => {}),
    });

    const res = await pm.start(defaultDesktopConfig('/tmp/home'), TEST_PATHS);
    expect(res.status).toBe('ERROR');
    expect(res.error).toContain('Java 17+ is required to run PeerForge Desktop');

    const p2p3 = new FakeProcess(305);
    const backend3 = new FakeProcess(306);
    const pm3 = new ProcessManager({
      readinessTimeoutMs: 500,
      readinessPollMs: 10,
      stopTimeoutMs: 50,
      mkdirFn: vi.fn(),
      spawnFn: (cmd) => (cmd === 'p2p-node' ? p2p3 : backend3),
      httpCheckFn: async () => {
        backend3.emit('error', new Error('EACCES permission denied'));
        return false;
      },
      killTreeFn: vi.fn(async () => {}),
    });
    const res3 = await pm3.start(defaultDesktopConfig('/tmp/home'), TEST_PATHS);
    expect(res3.status).toBe('ERROR');
    expect(res3.error).toContain('backend failed to start: EACCES permission denied');

    const p2p2 = new FakeProcess(303);
    const backend2 = new FakeProcess(304);
    const pm2 = new ProcessManager({
      readinessTimeoutMs: 500,
      readinessPollMs: 10,
      stopTimeoutMs: 50,
      mkdirFn: vi.fn(),
      spawnFn: (cmd) => (cmd === 'p2p-node' ? p2p2 : backend2),
      httpCheckFn: async () => {
        p2p2.emit('error', new Error('ENOENT p2p'));
        return false;
      },
      killTreeFn: vi.fn(async () => {}),
    });
    const res2 = await pm2.start(defaultDesktopConfig('/tmp/home'), TEST_PATHS);
    expect(res2.status).toBe('ERROR');
    expect(res2.error).toContain('p2p-node failed to start: ENOENT p2p');
  });

  it('handles backend exit, readiness timeout, and forced killTree fallback', async () => {
    const p2p = new FakeProcess(401);
    p2p.autoExitOnKill = false;
    p2p.throwOnKill = true;
    const backend = new FakeProcess(undefined);
    backend.autoExitOnKill = false;
    backend.stdout = null;
    backend.stderr = null;

    const killTreeFn = vi.fn(async () => {});

    const pm = new ProcessManager({
      readinessTimeoutMs: 25,
      readinessPollMs: 10,
      stopTimeoutMs: 20,
      mkdirFn: vi.fn(),
      spawnFn: (cmd) => (cmd === 'p2p-node' ? p2p : backend),
      httpCheckFn: async () => false,
      killTreeFn,
    });

    const res = await pm.start(defaultDesktopConfig('/tmp/home'), TEST_PATHS);
    expect(res.status).toBe('ERROR');
    expect(res.error).toContain('Backend did not become ready');
    expect(killTreeFn).toHaveBeenCalledWith(401);

    // Also verify backend unexpected exit message
    const p2pB = new FakeProcess(402);
    const backendB = new FakeProcess(403);
    const pmB = new ProcessManager({
      readinessTimeoutMs: 500,
      readinessPollMs: 10,
      stopTimeoutMs: 20,
      mkdirFn: vi.fn(),
      spawnFn: (cmd) => (cmd === 'p2p-node' ? p2pB : backendB),
      httpCheckFn: async () => {
        backendB.exitCode = null;
        backendB.emit('exit', null);
        return false;
      },
      killTreeFn: vi.fn(async () => {}),
    });
    const resB = await pmB.start(defaultDesktopConfig('/tmp/home'), TEST_PATHS);
    expect(resB.status).toBe('ERROR');
    expect(resB.error).toContain('backend exited unexpectedly (code null)');
  });

  it('covers defaultHttpCheckFn and createDefaultKillTreeFn helpers', async () => {
    const fetchSpy = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(new Response('ok', { status: 200 }))
      .mockRejectedValueOnce(new Error('conn refused'));

    expect(await defaultHttpCheckFn('http://127.0.0.1:8080/login')).toBe(true);
    expect(await defaultHttpCheckFn('http://127.0.0.1:8080/login')).toBe(false);
    fetchSpy.mockRestore();

    const linuxKill = createDefaultKillTreeFn('linux');
    await linuxKill(999999);
  });
});
