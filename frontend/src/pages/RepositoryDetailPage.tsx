import { FormEvent, useCallback, useEffect, useMemo, useState } from 'react';
import { useParams } from 'react-router-dom';
import { API_BASE_URL, apiClient } from '../api/client';
import { PullRequestsTab } from '../components/PullRequestsTab';
import type {
  BlobContentInfo,
  CollaboratorResponse,
  CommitInfo,
  GitRefInfo,
  RepositoryPeerInfo,
  RepositoryResponse,
  TreeEntryInfo,
} from '../types/api';

type DetailTab = 'code' | 'commits' | 'pulls' | 'peers' | 'settings';

const COMMITS_PAGE_SIZE = 20;

export function RepositoryDetailPage() {
  const { rid = '' } = useParams<{ rid: string }>();

  const [repo, setRepo] = useState<RepositoryResponse | null>(null);
  const [repoError, setRepoError] = useState<string | null>(null);
  const [loadingRepo, setLoadingRepo] = useState(true);

  const [peers, setPeers] = useState<RepositoryPeerInfo[]>([]);
  const [refs, setRefs] = useState<GitRefInfo[]>([]);
  const [selectedPeerId, setSelectedPeerId] = useState('');
  const [selectedRef, setSelectedRef] = useState('');

  const [activeTab, setActiveTab] = useState<DetailTab>('code');
  const [copiedUrl, setCopiedUrl] = useState(false);

  // Action feedback (announce / sync)
  const [syncPeerInput, setSyncPeerInput] = useState('');
  const [actionSuccess, setActionSuccess] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [busyAction, setBusyAction] = useState(false);

  // Code browser state
  const [currentPath, setCurrentPath] = useState('');
  const [treeEntries, setTreeEntries] = useState<TreeEntryInfo[]>([]);
  const [loadingTree, setLoadingTree] = useState(false);
  const [treeError, setTreeError] = useState<string | null>(null);
  const [selectedBlob, setSelectedBlob] = useState<BlobContentInfo | null>(null);
  const [loadingBlob, setLoadingBlob] = useState(false);
  const [blobError, setBlobError] = useState<string | null>(null);

  // Commits state
  const [commits, setCommits] = useState<CommitInfo[]>([]);
  const [commitOffset, setCommitOffset] = useState(0);
  const [loadingCommits, setLoadingCommits] = useState(false);
  const [commitsError, setCommitsError] = useState<string | null>(null);

  // Collaborators & settings state
  const [collaborators, setCollaborators] = useState<CollaboratorResponse[]>([]);
  const [newCollabUsername, setNewCollabUsername] = useState('');
  const [policySuccess, setPolicySuccess] = useState<string | null>(null);
  const [policyError, setPolicyError] = useState<string | null>(null);
  const [loadingPolicy, setLoadingPolicy] = useState(false);

  const cloneUrl = useMemo(() => {
    if (selectedPeerId) {
      return `${API_BASE_URL}/git/peers/${selectedPeerId}/${rid}.git`;
    }
    return `${API_BASE_URL}/git/${rid}.git`;
  }, [rid, selectedPeerId]);

  const loadRepoAndPeers = useCallback(async () => {
    if (!rid) return;
    setLoadingRepo(true);
    setRepoError(null);
    try {
      const [repoData, peerList] = await Promise.all([
        apiClient.getRepository(rid),
        apiClient.listPeers(rid),
      ]);
      setRepo(repoData);
      setPeers(peerList);
    } catch (err) {
      setRepoError(err instanceof Error ? err.message : 'Failed to load repository');
    } finally {
      setLoadingRepo(false);
    }
  }, [rid]);

  const loadRefs = useCallback(async () => {
    if (!rid) return;
    try {
      const refList = await apiClient.listRefs(rid, selectedPeerId || undefined);
      setRefs(refList);
      setSelectedRef((prev) => {
        if (prev && refList.some((r) => r.refName === prev)) {
          return prev;
        }
        const mainRef = refList.find((r) => r.refName === 'refs/heads/main');
        return mainRef ? mainRef.refName : refList[0]?.refName ?? '';
      });
    } catch {
      setRefs([]);
    }
  }, [rid, selectedPeerId]);

  const loadTree = useCallback(
    async (pathToLoad: string) => {
      if (!rid) return;
      setLoadingTree(true);
      setTreeError(null);
      try {
        const entries = await apiClient.listTree(rid, {
          ref: selectedRef || undefined,
          peerId: selectedPeerId || undefined,
          path: pathToLoad,
        });
        setTreeEntries(entries);
      } catch (err) {
        setTreeEntries([]);
        setTreeError(err instanceof Error ? err.message : 'Failed to load directory tree');
      } finally {
        setLoadingTree(false);
      }
    },
    [rid, selectedRef, selectedPeerId]
  );

  const loadCommits = useCallback(
    async (offset: number) => {
      if (!rid) return;
      setLoadingCommits(true);
      setCommitsError(null);
      try {
        const list = await apiClient.listCommits(rid, {
          ref: selectedRef || undefined,
          peerId: selectedPeerId || undefined,
          limit: COMMITS_PAGE_SIZE,
          offset,
        });
        setCommits(list);
      } catch (err) {
        setCommits([]);
        setCommitsError(err instanceof Error ? err.message : 'Failed to load commits');
      } finally {
        setLoadingCommits(false);
      }
    },
    [rid, selectedRef, selectedPeerId]
  );

  const loadCollaborators = useCallback(async () => {
    if (!rid) return;
    setLoadingPolicy(true);
    try {
      const list = await apiClient.listCollaborators(rid);
      setCollaborators(list);
    } catch (err) {
      setPolicyError(err instanceof Error ? err.message : 'Failed to load collaborators');
    } finally {
      setLoadingPolicy(false);
    }
  }, [rid]);

  useEffect(() => {
    void loadRepoAndPeers();
    void loadCollaborators();
  }, [loadRepoAndPeers, loadCollaborators]);

  useEffect(() => {
    void loadRefs();
  }, [loadRefs]);

  useEffect(() => {
    setSelectedBlob(null);
    setBlobError(null);
    void loadTree(currentPath);
  }, [currentPath, loadTree]);

  useEffect(() => {
    if (activeTab === 'commits') {
      void loadCommits(commitOffset);
    }
  }, [activeTab, commitOffset, loadCommits]);

  const handleCopyCloneUrl = async () => {
    try {
      await navigator.clipboard.writeText(cloneUrl);
      setCopiedUrl(true);
      setTimeout(() => setCopiedUrl(false), 1500);
    } catch {
      // Clipboard may be unavailable in test environments.
    }
  };

  const handleOpenBlob = async (filePath: string) => {
    setLoadingBlob(true);
    setBlobError(null);
    try {
      const blob = await apiClient.getBlob(rid, {
        ref: selectedRef || undefined,
        peerId: selectedPeerId || undefined,
        path: filePath,
      });
      setSelectedBlob(blob);
    } catch (err) {
      setSelectedBlob(null);
      setBlobError(err instanceof Error ? err.message : 'Failed to load file');
    } finally {
      setLoadingBlob(false);
    }
  };

  const handleAnnounce = async () => {
    setBusyAction(true);
    setActionSuccess(null);
    setActionError(null);
    try {
      const res = await apiClient.announceRepository(rid);
      setActionSuccess(
        `Announced ${res.refCount} ref(s) from peer ${res.peerId} (digest ${res.refsDigest.slice(0, 12)}...)`
      );
      await loadRepoAndPeers();
    } catch (err) {
      setActionError(err instanceof Error ? err.message : 'Announce failed');
    } finally {
      setBusyAction(false);
    }
  };

  const handleSync = async (overridePeerId?: string) => {
    setBusyAction(true);
    setActionSuccess(null);
    setActionError(null);
    const target = overridePeerId ?? (syncPeerInput.trim() || selectedPeerId || undefined);
    try {
      const res = await apiClient.syncRepository(rid, target);
      setActionSuccess(
        `Synced ${res.refsUpdated} ref(s) from ${res.syncedPeers.length} peer(s): ${res.syncedPeers.join(', ')}`
      );
      await Promise.all([loadRepoAndPeers(), loadRefs(), loadTree(currentPath)]);
    } catch (err) {
      setActionError(err instanceof Error ? err.message : 'Sync failed');
    } finally {
      setBusyAction(false);
    }
  };

  const handleAddCollaborator = async (e: FormEvent) => {
    e.preventDefault();
    setPolicyError(null);
    setPolicySuccess(null);
    try {
      const added = await apiClient.addCollaborator(rid, newCollabUsername.trim());
      setNewCollabUsername('');
      setPolicySuccess(`Added collaborator ${added.username}`);
      await loadCollaborators();
    } catch (err) {
      setPolicyError(err instanceof Error ? err.message : 'Failed to add collaborator');
    }
  };

  const handleRemoveCollaborator = async (username: string) => {
    setPolicyError(null);
    setPolicySuccess(null);
    try {
      await apiClient.removeCollaborator(rid, username);
      setPolicySuccess(`Removed collaborator ${username}`);
      await loadCollaborators();
    } catch (err) {
      setPolicyError(err instanceof Error ? err.message : 'Failed to remove collaborator');
    }
  };

  const handleToggleForcePush = async () => {
    if (!repo) return;
    setPolicyError(null);
    setPolicySuccess(null);
    try {
      const updated = await apiClient.updateSettings(rid, !repo.allowForcePush);
      setRepo({ ...repo, allowForcePush: updated.allowForcePush });
      setPolicySuccess(
        `Force push ${updated.allowForcePush ? 'enabled' : 'disabled'} for ${repo.name}`
      );
    } catch (err) {
      setPolicyError(err instanceof Error ? err.message : 'Failed to update settings');
    }
  };

  const breadcrumbs = useMemo(() => {
    if (!currentPath) return [];
    const parts = currentPath.split('/');
    return parts.map((part, idx) => ({
      label: part,
      path: parts.slice(0, idx + 1).join('/'),
    }));
  }, [currentPath]);

  if (loadingRepo) {
    return <p className="muted">Loading repository...</p>;
  }

  if (repoError || !repo) {
    return (
      <div className="alert-error" role="alert">
        {repoError || 'Repository not found'}
      </div>
    );
  }

  return (
    <div className="stack">
      <section className="card stack">
        <div className="row-between">
          <div>
            <h1>{repo.name}</h1>
            {repo.description && <p className="muted">{repo.description}</p>}
          </div>
          <div className="badge-row">
            <span className="badge">Owner: {repo.ownerUsername ?? 'replicated'}</span>
            <span className="badge">
              Force Push: {repo.allowForcePush ? 'Enabled' : 'Disabled'}
            </span>
          </div>
        </div>

        <div className="small muted">
          RID: <code className="mono">{repo.rid}</code>
        </div>

        <div className="clone-row">
          <label className="small muted" htmlFor="clone-url-input">
            Git Clone URL:
          </label>
          <input
            id="clone-url-input"
            type="text"
            readOnly
            value={cloneUrl}
            className="mono clone-input"
          />
          <button type="button" className="btn-secondary" onClick={() => void handleCopyCloneUrl()}>
            {copiedUrl ? 'Copied' : 'Copy'}
          </button>
        </div>

        <div className="controls-bar">
          <label className="inline-field">
            <span>Peer:</span>
            <select
              aria-label="Peer selector"
              value={selectedPeerId}
              onChange={(e) => {
                setSelectedPeerId(e.target.value);
                setCurrentPath('');
                setCommitOffset(0);
              }}
            >
              <option value="">Default / Local</option>
              {peers.map((p) => (
                <option key={p.peerId} value={p.peerId}>
                  {p.peerId}
                </option>
              ))}
            </select>
          </label>

          <label className="inline-field">
            <span>Ref:</span>
            <select
              aria-label="Ref selector"
              value={selectedRef}
              onChange={(e) => {
                setSelectedRef(e.target.value);
                setCurrentPath('');
                setCommitOffset(0);
              }}
            >
              <option value="">Default (HEAD)</option>
              {refs.map((r) => (
                <option key={`${r.peerId ?? 'std'}:${r.refName}`} value={r.refName}>
                  {r.refName}
                </option>
              ))}
            </select>
          </label>

          <button type="button" onClick={() => void handleAnnounce()} disabled={busyAction}>
            Announce
          </button>

          <div className="inline-field">
            <input
              type="text"
              placeholder="Optional peerId to sync..."
              value={syncPeerInput}
              onChange={(e) => setSyncPeerInput(e.target.value)}
            />
            <button
              type="button"
              className="btn-secondary"
              onClick={() => void handleSync()}
              disabled={busyAction}
            >
              Sync
            </button>
          </div>
        </div>

        {actionSuccess && <div className="alert-success">{actionSuccess}</div>}
        {actionError && (
          <div className="alert-error" role="alert">
            {actionError}
          </div>
        )}
      </section>

      <div className="tabs" role="tablist">
        <button
          type="button"
          role="tab"
          aria-selected={activeTab === 'code'}
          className={activeTab === 'code' ? 'tab active' : 'tab'}
          onClick={() => setActiveTab('code')}
        >
          Code
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={activeTab === 'commits'}
          className={activeTab === 'commits' ? 'tab active' : 'tab'}
          onClick={() => setActiveTab('commits')}
        >
          Commits
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={activeTab === 'pulls'}
          className={activeTab === 'pulls' ? 'tab active' : 'tab'}
          onClick={() => setActiveTab('pulls')}
        >
          Pull Requests
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={activeTab === 'peers'}
          className={activeTab === 'peers' ? 'tab active' : 'tab'}
          onClick={() => setActiveTab('peers')}
        >
          Peers ({peers.length})
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={activeTab === 'settings'}
          className={activeTab === 'settings' ? 'tab active' : 'tab'}
          onClick={() => setActiveTab('settings')}
        >
          Collaborators &amp; Settings
        </button>
      </div>

      {activeTab === 'code' && (
        <section className="card stack">
          <div className="breadcrumbs">
            <button type="button" className="link-btn" onClick={() => setCurrentPath('')}>
              root
            </button>
            {breadcrumbs.map((bc) => (
              <span key={bc.path}>
                {' / '}
                <button
                  type="button"
                  className="link-btn"
                  onClick={() => setCurrentPath(bc.path)}
                >
                  {bc.label}
                </button>
              </span>
            ))}
          </div>

          {treeError && (
            <div className="alert-error" role="alert">
              {treeError}
            </div>
          )}

          {loadingTree ? (
            <p className="muted">Loading tree...</p>
          ) : treeEntries.length === 0 && !currentPath ? (
            <p className="muted">
              Repository is empty — push commits via git to view files.
            </p>
          ) : (
            <table className="data-table">
              <thead>
                <tr>
                  <th>Name</th>
                  <th>Type</th>
                  <th>Size</th>
                  <th>OID</th>
                </tr>
              </thead>
              <tbody>
                {treeEntries.map((entry) => (
                  <tr key={entry.path}>
                    <td>
                      <button
                        type="button"
                        className="link-btn"
                        onClick={() => {
                          if (entry.type === 'TREE') {
                            setCurrentPath(entry.path);
                          } else {
                            void handleOpenBlob(entry.path);
                          }
                        }}
                      >
                        {entry.type === 'TREE' ? `${entry.name}/` : entry.name}
                      </button>
                    </td>
                    <td>{entry.type}</td>
                    <td>{entry.type === 'BLOB' ? `${entry.size} B` : '-'}</td>
                    <td>
                      <code className="mono">{entry.oid.slice(0, 10)}</code>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}

          {loadingBlob && <p className="muted">Loading file...</p>}
          {blobError && (
            <div className="alert-error" role="alert">
              {blobError}
            </div>
          )}
          {selectedBlob && (
            <div className="blob-viewer stack">
              <div className="row-between">
                <strong>{selectedBlob.path}</strong>
                <span className="muted small">
                  {selectedBlob.size} bytes · OID <code>{selectedBlob.oid.slice(0, 10)}</code>
                </span>
              </div>
              {selectedBlob.binary ? (
                <p className="muted">Binary file ({selectedBlob.size} bytes) — preview unavailable.</p>
              ) : (
                <>
                  {selectedBlob.truncated && (
                    <div className="alert-info">
                      File exceeded 1 MiB preview cap and was truncated.
                    </div>
                  )}
                  <pre className="code-block">
                    <code>{selectedBlob.content ?? ''}</code>
                  </pre>
                </>
              )}
            </div>
          )}
        </section>
      )}

      {activeTab === 'commits' && (
        <section className="card stack">
          {commitsError && (
            <div className="alert-error" role="alert">
              {commitsError}
            </div>
          )}
          {loadingCommits ? (
            <p className="muted">Loading commits...</p>
          ) : commits.length === 0 ? (
            <p className="muted">No commits found.</p>
          ) : (
            <table className="data-table">
              <thead>
                <tr>
                  <th>Commit</th>
                  <th>Message</th>
                  <th>Author</th>
                  <th>Date</th>
                </tr>
              </thead>
              <tbody>
                {commits.map((c) => (
                  <tr key={c.oid}>
                    <td>
                      <code className="mono">{c.shortOid}</code>
                    </td>
                    <td>{c.shortMessage}</td>
                    <td>{c.authorName}</td>
                    <td>{new Date(c.commitTime).toLocaleString()}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          <div className="row-between">
            <button
              type="button"
              className="btn-secondary"
              disabled={commitOffset === 0}
              onClick={() => setCommitOffset((o) => Math.max(0, o - COMMITS_PAGE_SIZE))}
            >
              Previous
            </button>
            <span className="muted small">Offset {commitOffset}</span>
            <button
              type="button"
              className="btn-secondary"
              disabled={commits.length < COMMITS_PAGE_SIZE}
              onClick={() => setCommitOffset((o) => o + COMMITS_PAGE_SIZE)}
            >
              Next
            </button>
          </div>
        </section>
      )}

      {activeTab === 'pulls' && (
        <PullRequestsTab rid={rid} peers={peers} refs={refs} />
      )}

      {activeTab === 'peers' && (
        <section className="card stack">
          {peers.length === 0 ? (
            <p className="muted">No replicated or local peer namespaces recorded yet.</p>
          ) : (
            <table className="data-table">
              <thead>
                <tr>
                  <th>Peer ID</th>
                  <th>Local Namespace</th>
                  <th>SigRef Timestamp</th>
                  <th>Last Synced</th>
                  <th>Refs Digest</th>
                  <th>Actions</th>
                </tr>
              </thead>
              <tbody>
                {peers.map((peer) => (
                  <tr key={peer.peerId}>
                    <td>
                      <code className="mono">{peer.peerId}</code>
                    </td>
                    <td>{peer.hasLocalNamespace ? 'Yes' : 'No'}</td>
                    <td>{peer.lastSigrefTimestamp ?? '-'}</td>
                    <td>
                      {peer.lastSyncedAt ? new Date(peer.lastSyncedAt).toLocaleString() : '-'}
                    </td>
                    <td>
                      <code className="mono">
                        {peer.refsDigest ? `${peer.refsDigest.slice(0, 12)}...` : '-'}
                      </code>
                    </td>
                    <td>
                      <div className="btn-group">
                        <button
                          type="button"
                          className="btn-secondary"
                          onClick={() => {
                            setSelectedPeerId(peer.peerId);
                            setCurrentPath('');
                            setActiveTab('code');
                          }}
                        >
                          Browse
                        </button>
                        <button
                          type="button"
                          className="btn-secondary"
                          disabled={busyAction}
                          onClick={() => void handleSync(peer.peerId)}
                        >
                          Sync
                        </button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </section>
      )}

      {activeTab === 'settings' && (
        <section className="card stack">
          {policySuccess && <div className="alert-success">{policySuccess}</div>}
          {policyError && (
            <div className="alert-error" role="alert">
              {policyError}
            </div>
          )}

          <div className="stack">
            <h2>Force-Push Policy</h2>
            <div className="row-between">
              <span>
                Allow non-fast-forward pushes (<code>allowForcePush</code>):{' '}
                <strong>{repo.allowForcePush ? 'Enabled' : 'Disabled'}</strong>
              </span>
              <button type="button" onClick={() => void handleToggleForcePush()}>
                {repo.allowForcePush ? 'Disable Force Push' : 'Enable Force Push'}
              </button>
            </div>
          </div>

          <hr />

          <div className="stack">
            <h2>Collaborators ({collaborators.length})</h2>
            <form onSubmit={handleAddCollaborator} className="inline-field">
              <input
                type="text"
                aria-label="Collaborator username"
                placeholder="Username to add..."
                value={newCollabUsername}
                onChange={(e) => setNewCollabUsername(e.target.value)}
                required
              />
              <button type="submit">Add Collaborator</button>
            </form>

            {loadingPolicy ? (
              <p className="muted">Loading collaborators...</p>
            ) : collaborators.length === 0 ? (
              <p className="muted">No collaborators added yet.</p>
            ) : (
              <table className="data-table">
                <thead>
                  <tr>
                    <th>Username</th>
                    <th>Role</th>
                    <th>Added By</th>
                    <th>Added At</th>
                    <th>Action</th>
                  </tr>
                </thead>
                <tbody>
                  {collaborators.map((collab) => (
                    <tr key={collab.username}>
                      <td>{collab.username}</td>
                      <td>{collab.role}</td>
                      <td>{collab.addedBy}</td>
                      <td>{new Date(collab.createdAt).toLocaleString()}</td>
                      <td>
                        <button
                          type="button"
                          className="btn-danger"
                          onClick={() => void handleRemoveCollaborator(collab.username)}
                        >
                          Remove
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        </section>
      )}
    </div>
  );
}
