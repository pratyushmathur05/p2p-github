const api = window.peerforgeDesktop;

const statusBadge = document.getElementById('status-badge');
const errorBanner = document.getElementById('error-banner');
const toggleNodeBtn = document.getElementById('toggle-node-btn');
const toggleSettingsBtn = document.getElementById('toggle-settings-btn');
const toggleLogsBtn = document.getElementById('toggle-logs-btn');
const closeLogsBtn = document.getElementById('close-logs-btn');
const settingsPanel = document.getElementById('settings-panel');
const settingsForm = document.getElementById('settings-form');
const settingsFeedback = document.getElementById('settings-feedback');
const logsDrawer = document.getElementById('logs-drawer');
const logsOutput = document.getElementById('logs-output');
const welcomeCard = document.getElementById('welcome-card');
const appFrame = document.getElementById('app-frame');

let currentStatus = 'STOPPED';

function renderStatus(snapshot) {
  currentStatus = snapshot.status;
  statusBadge.textContent = snapshot.status;
  statusBadge.className = `badge badge-${snapshot.status.toLowerCase()}`;

  if (snapshot.error) {
    errorBanner.textContent = snapshot.error;
    errorBanner.classList.remove('hidden');
  } else {
    errorBanner.textContent = '';
    errorBanner.classList.add('hidden');
  }

  if (snapshot.status === 'STARTING') {
    toggleNodeBtn.textContent = 'Starting...';
    toggleNodeBtn.disabled = true;
  } else if (snapshot.status === 'RUNNING') {
    toggleNodeBtn.textContent = 'Stop Node';
    toggleNodeBtn.disabled = false;
  } else {
    toggleNodeBtn.textContent = 'Start Node';
    toggleNodeBtn.disabled = false;
  }

  if (snapshot.status === 'RUNNING' && snapshot.backendUrl) {
    welcomeCard.classList.add('hidden');
    appFrame.classList.remove('hidden');
    if (appFrame.src !== `${snapshot.backendUrl}/`) {
      appFrame.src = `${snapshot.backendUrl}/`;
    }
  } else {
    appFrame.classList.add('hidden');
    appFrame.src = 'about:blank';
    welcomeCard.classList.remove('hidden');
  }
}

function appendLogLine(entry) {
  const line = `[${entry.timestamp}] [${entry.source}] ${entry.line}\n`;
  logsOutput.textContent += line;
  logsOutput.scrollTop = logsOutput.scrollHeight;
}

function populateSettingsForm(cfg) {
  document.getElementById('cfg-bootstrap').value = cfg.bootstrapMultiaddr || '';
  document.getElementById('cfg-listen-port').value = String(cfg.listenPort);
  document.getElementById('cfg-dht-mode').value = cfg.dhtMode;
  document.getElementById('cfg-reachability').value = cfg.reachability;
  document.getElementById('cfg-backend-port').value = String(cfg.backendPort);
  document.getElementById('cfg-grpc-port').value = String(cfg.grpcPort);
  document.getElementById('cfg-git-backend-port').value = String(cfg.gitBackendPort);
  document.getElementById('cfg-data-dir').value = cfg.dataDir;
  document.getElementById('cfg-auto-relay').checked = Boolean(cfg.enableAutoRelay);
  document.getElementById('cfg-hole-punching').checked = Boolean(cfg.enableHolePunching);
}

toggleNodeBtn.addEventListener('click', async () => {
  if (currentStatus === 'RUNNING') {
    await api.stopNode();
  } else {
    await api.startNode();
  }
});

toggleSettingsBtn.addEventListener('click', () => {
  settingsPanel.classList.toggle('hidden');
});

toggleLogsBtn.addEventListener('click', () => {
  logsDrawer.classList.toggle('hidden');
});

closeLogsBtn.addEventListener('click', () => {
  logsDrawer.classList.add('hidden');
});

settingsForm.addEventListener('submit', async (e) => {
  e.preventDefault();
  settingsFeedback.textContent = '';
  try {
    const updated = await api.saveConfig({
      bootstrapMultiaddr: document.getElementById('cfg-bootstrap').value,
      listenPort: Number(document.getElementById('cfg-listen-port').value),
      dhtMode: document.getElementById('cfg-dht-mode').value,
      reachability: document.getElementById('cfg-reachability').value,
      backendPort: Number(document.getElementById('cfg-backend-port').value),
      grpcPort: Number(document.getElementById('cfg-grpc-port').value),
      gitBackendPort: Number(document.getElementById('cfg-git-backend-port').value),
      dataDir: document.getElementById('cfg-data-dir').value,
      enableAutoRelay: document.getElementById('cfg-auto-relay').checked,
      enableHolePunching: document.getElementById('cfg-hole-punching').checked,
    });
    populateSettingsForm(updated);
    settingsFeedback.textContent = 'Saved.';
  } catch (err) {
    settingsFeedback.textContent = err instanceof Error ? err.message : 'Save failed';
  }
});

(async () => {
  api.onStatus(renderStatus);
  api.onLog(appendLogLine);
  const [status, cfg, logs] = await Promise.all([
    api.getStatus(),
    api.getConfig(),
    api.getLogs(),
  ]);
  renderStatus(status);
  populateSettingsForm(cfg);
  for (const entry of logs) {
    appendLogLine(entry);
  }
})();
