import { useCallback, useEffect, useState } from 'react';
import { apiClient } from '../api/client';
import type { P2PStatusResponse } from '../types/api';

export function P2PStatusPage() {
  const [status, setStatus] = useState<P2PStatusResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const loadStatus = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const data = await apiClient.getP2PStatus();
      setStatus(data);
    } catch (err) {
      setStatus(null);
      setError(err instanceof Error ? err.message : 'Failed to fetch P2P status');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadStatus();
  }, [loadStatus]);

  return (
    <div className="stack">
      <div className="row-between">
        <h1>P2P Network Status</h1>
        <button type="button" onClick={() => void loadStatus()} disabled={loading}>
          {loading ? 'Refreshing...' : 'Refresh'}
        </button>
      </div>

      {error && (
        <div className="alert-error" role="alert">
          P2P node unavailable or disabled: {error}
        </div>
      )}

      {status && (
        <div className="card stack">
          <div>
            <strong>Status:</strong> <span className="badge-ok">P2P Enabled</span>
          </div>
          <div>
            <strong>Local Peer ID:</strong>{' '}
            <code className="mono">{status.peerId || 'N/A'}</code>
          </div>
          <div>
            <strong>Listen Addresses ({status.listenAddrs.length}):</strong>
            {status.listenAddrs.length === 0 ? (
              <p className="muted">None</p>
            ) : (
              <ul className="mono-list">
                {status.listenAddrs.map((addr) => (
                  <li key={addr}>
                    <code>{addr}</code>
                  </li>
                ))}
              </ul>
            )}
          </div>
          <div>
            <strong>Connected Peers ({status.connectedPeers.length}):</strong>
            {status.connectedPeers.length === 0 ? (
              <p className="muted">No connected peers</p>
            ) : (
              <ul className="mono-list">
                {status.connectedPeers.map((peer) => (
                  <li key={peer}>
                    <code>{peer}</code>
                  </li>
                ))}
              </ul>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
