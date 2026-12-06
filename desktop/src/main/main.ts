import path from 'node:path';
import { app, BrowserWindow, ipcMain } from 'electron';
import { ConfigStore } from './configStore';
import { resolveRuntimePaths } from './processArgs';
import { ProcessManager } from './processManager';
import type { DesktopConfig, LogEntry, StatusSnapshot } from '../shared/types';

let mainWindow: BrowserWindow | null = null;
let configStore: ConfigStore;
const processManager = new ProcessManager();
let isQuitting = false;

function createMainWindow(): BrowserWindow {
  const win = new BrowserWindow({
    width: 1280,
    height: 840,
    title: 'PeerForge Desktop',
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      preload: path.join(__dirname, '../preload/preload.js'),
    },
  });

  const rendererHtml = path.resolve(__dirname, '../../src/renderer/index.html');
  void win.loadFile(rendererHtml);

  win.on('closed', () => {
    if (mainWindow === win) {
      mainWindow = null;
    }
  });

  return win;
}

function registerIpcHandlers(): void {
  ipcMain.handle('peerforge:get-status', () => processManager.getStatus());
  ipcMain.handle('peerforge:get-config', () => configStore.load());
  ipcMain.handle('peerforge:save-config', (_event, partial: Partial<DesktopConfig>) =>
    configStore.save(partial)
  );
  ipcMain.handle('peerforge:get-logs', () => processManager.getLogs());
  ipcMain.handle('peerforge:start-node', async () => {
    const cfg = configStore.load();
    const paths = resolveRuntimePaths({
      isPackaged: app.isPackaged,
      appPath: app.getAppPath(),
      resourcesPath: process.resourcesPath,
    });
    return processManager.start(cfg, paths);
  });
  ipcMain.handle('peerforge:stop-node', async () => processManager.stop());

  processManager.on('status', (snapshot: StatusSnapshot) => {
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('peerforge:status', snapshot);
    }
  });
  processManager.on('log', (entry: LogEntry) => {
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('peerforge:log', entry);
    }
  });
}

app.whenReady().then(() => {
  configStore = new ConfigStore(app.getPath('userData'));
  registerIpcHandlers();
  mainWindow = createMainWindow();

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) {
      mainWindow = createMainWindow();
    }
  });
});

app.on('before-quit', (event) => {
  if (!isQuitting) {
    event.preventDefault();
    isQuitting = true;
    void processManager.stop().finally(() => {
      app.quit();
    });
  }
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') {
    app.quit();
  }
});
