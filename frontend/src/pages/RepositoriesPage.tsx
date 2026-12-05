import { FormEvent, useCallback, useEffect, useMemo, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { apiClient } from '../api/client';
import type { RepositoryResponse } from '../types/api';

export function RepositoriesPage() {
  const navigate = useNavigate();
  const [repos, setRepos] = useState<RepositoryResponse[]>([]);
  const [search, setSearch] = useState('');
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);

  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [creatorPeerId, setCreatorPeerId] = useState('');
  const [nonce, setNonce] = useState('');
  const [p2pAutoFilled, setP2pAutoFilled] = useState(false);
  const [createError, setCreateError] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);

  const loadRepositories = useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    try {
      const list = await apiClient.listRepositories();
      setRepos(list);
    } catch (err) {
      setLoadError(err instanceof Error ? err.message : 'Failed to load repositories');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadRepositories();
    apiClient
      .getP2PStatus()
      .then((status) => {
        if (status.peerId) {
          setCreatorPeerId((prev) => prev || status.peerId);
          setP2pAutoFilled(true);
        }
      })
      .catch(() => {
        // P2P may be disabled; user can enter creatorPeerId manually.
        setP2pAutoFilled(false);
      });
  }, [loadRepositories]);

  const filteredRepos = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return repos;
    return repos.filter(
      (r) =>
        r.name.toLowerCase().includes(q) ||
        r.rid.toLowerCase().includes(q) ||
        (r.description ?? '').toLowerCase().includes(q)
    );
  }, [repos, search]);

  const handleCreate = async (e: FormEvent) => {
    e.preventDefault();
    setCreateError(null);
    setCreating(true);
    try {
      const created = await apiClient.createRepository({
        name: name.trim(),
        description: description.trim() || undefined,
        creatorPeerId: creatorPeerId.trim(),
        nonce: nonce.trim() || undefined,
      });
      navigate(`/repos/${created.rid}`);
    } catch (err) {
      setCreateError(err instanceof Error ? err.message : 'Failed to create repository');
    } finally {
      setCreating(false);
    }
  };

  return (
    <div className="stack">
      <h1>Repositories</h1>

      <section className="card stack">
        <h2>Create Repository</h2>
        {createError && (
          <div className="alert-error" role="alert">
            {createError}
          </div>
        )}
        <form onSubmit={handleCreate} className="grid-form">
          <label className="field">
            <span>Repository Name</span>
            <input
              type="text"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="my-repo"
              required
              maxLength={100}
            />
          </label>
          <label className="field">
            <span>
              Creator Peer ID{' '}
              {p2pAutoFilled && <small className="muted">(auto-filled from P2P node)</small>}
            </span>
            <input
              type="text"
              value={creatorPeerId}
              onChange={(e) => setCreatorPeerId(e.target.value)}
              placeholder="12D3KooW..."
              required
              maxLength={128}
            />
          </label>
          <label className="field">
            <span>Description (optional)</span>
            <input
              type="text"
              value={description}
              onChange={(e) => setDescription(e.target.value)}
              placeholder="Decentralized repository"
              maxLength={2000}
            />
          </label>
          <label className="field">
            <span>Nonce (optional)</span>
            <input
              type="text"
              value={nonce}
              onChange={(e) => setNonce(e.target.value)}
              placeholder="Auto-generated if blank"
              maxLength={128}
            />
          </label>
          <div>
            <button type="submit" disabled={creating}>
              {creating ? 'Creating...' : 'Create Repository'}
            </button>
          </div>
        </form>
      </section>

      <section className="card stack">
        <div className="row-between">
          <h2>All Repositories ({filteredRepos.length})</h2>
          <input
            type="search"
            aria-label="Search repositories"
            placeholder="Filter by name, RID, or description..."
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            className="search-input"
          />
        </div>

        {loadError && (
          <div className="alert-error" role="alert">
            {loadError}
          </div>
        )}

        {loading ? (
          <p className="muted">Loading repositories...</p>
        ) : filteredRepos.length === 0 ? (
          <p className="muted">No repositories found.</p>
        ) : (
          <table className="data-table">
            <thead>
              <tr>
                <th>Name</th>
                <th>RID</th>
                <th>Owner</th>
                <th>Creator Peer ID</th>
                <th>Created</th>
              </tr>
            </thead>
            <tbody>
              {filteredRepos.map((repo) => (
                <tr key={repo.rid}>
                  <td>
                    <Link to={`/repos/${repo.rid}`}>
                      <strong>{repo.name}</strong>
                    </Link>
                    {repo.description && <div className="muted small">{repo.description}</div>}
                  </td>
                  <td>
                    <code className="mono">{repo.rid.slice(0, 16)}...</code>
                  </td>
                  <td>{repo.ownerUsername ?? <span className="muted">replicated</span>}</td>
                  <td>
                    <code className="mono">{repo.creatorPeerId.slice(0, 16)}...</code>
                  </td>
                  <td>{new Date(repo.createdAt).toLocaleString()}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>
    </div>
  );
}
