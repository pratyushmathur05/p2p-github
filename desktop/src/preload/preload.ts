import { contextBridge, ipcRenderer } from 'electron';
import type {
  DesktopConfig,
  LogEntry,
  PeerForgeDesktopApi,
  StatusSnapshot,
} from '../shared/types';

const api: PeerForgeDesktopApi = {
  getStatus: () => ipcRenderer.invoke('peerforge:get-status'),
  getConfig: () => ipcRenderer.invoke('peerforge:get-config'),
  saveConfig: (partial: Partial<DesktopConfig>) =>
    ipcRenderer.invoke('peerforge:save-config', partial),
  startNode: () => ipcRenderer.invoke('peerforge:start-node'),
  stopNode: () => ipcRenderer.invoke('peerforge:stop-node'),
  getLogs: () => ipcRenderer.invoke('peerforge:get-logs'),
  onStatus: (cb: (snapshot: StatusSnapshot) => void) => {
    const handler = (_event: Electron.IpcRendererEvent, snapshot: StatusSnapshot) => cb(snapshot);
    ipcRenderer.on('peerforge:status', handler);
    return () => {
      ipcRenderer.removeListener('peerforge:status', handler);
    };
  },
  onLog: (cb: (entry: LogEntry) => void) => {
    const handler = (_event: Electron.IpcRendererEvent, entry: LogEntry) => cb(entry);
    ipcRenderer.on('peerforge:log', handler);
    return () => {
      ipcRenderer.removeListener('peerforge:log', handler);
    };
  },
};

contextBridge.exposeInMainWorld('peerforgeDesktop', api);
