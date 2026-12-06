export type DhtMode = 'auto' | 'client' | 'server';
export type ReachabilityMode = 'auto' | 'public' | 'private';
export type NodeRuntimeStatus = 'STOPPED' | 'STARTING' | 'RUNNING' | 'ERROR';

export interface DesktopConfig {
  bootstrapMultiaddr: string;
  listenPort: number;
  dhtMode: DhtMode;
  enableAutoRelay: boolean;
  enableHolePunching: boolean;
  reachability: ReachabilityMode;
  backendPort: number;
  grpcPort: number;
  gitBackendPort: number;
  dataDir: string;
}

export interface StatusSnapshot {
  status: NodeRuntimeStatus;
  error: string | null;
  backendUrl: string | null;
}

export interface LogEntry {
  timestamp: string;
  source: 'p2p-node' | 'backend' | 'desktop';
  line: string;
}

export interface PeerForgeDesktopApi {
  getStatus: () => Promise<StatusSnapshot>;
  getConfig: () => Promise<DesktopConfig>;
  saveConfig: (partial: Partial<DesktopConfig>) => Promise<DesktopConfig>;
  startNode: () => Promise<StatusSnapshot>;
  stopNode: () => Promise<StatusSnapshot>;
  getLogs: () => Promise<LogEntry[]>;
  onStatus: (cb: (snapshot: StatusSnapshot) => void) => () => void;
  onLog: (cb: (entry: LogEntry) => void) => () => void;
}
