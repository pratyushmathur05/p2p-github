import { FormEvent, useCallback, useEffect, useState } from 'react';
import { apiClient } from '../api/client';
import type {
  GitRefInfo,
  MergeStrategyType,
  PullRequestCommentResponse,
  PullRequestDiffResponse,
  PullRequestResponse,
  RepositoryPeerInfo,
} from '../types/api';

type StatusFilter = 'ALL' | 'OPEN' | 'MERGED' | 'CLOSED';

interface PullRequestsTabProps {
  rid: string;
  peers: RepositoryPeerInfo[];
  refs: GitRefInfo[];
}

function statusBadgeClass(status: PullRequestResponse['status']): string {
  switch (status) {
    case 'OPEN':
      return 'badge badge-open';
    case 'MERGED':
      return 'badge badge-merged';
    case 'CLOSED':
      return 'badge badge-closed';
  }
}

export function PullRequestsTab({ rid, peers, refs }: PullRequestsTabProps) {
  const [statusFilter, setStatusFilter] = useState<StatusFilter>('ALL');
  const [prs, setPrs] = useState<PullRequestResponse[]>([]);
  const [loadingList, setLoadingList] = useState(false);
  const [listError, setListError] = useState<string | null>(null);

  // Create PR form state
  const [showCreateForm, setShowCreateForm] = useState(false);
  const [title, setTitle] = useState('');
  const [description, setDescription] = useState('');
  const [sourceRef, setSourceRef] = useState('');
  const [sourcePeerId, setSourcePeerId] = useState('');
  const [targetRef, setTargetRef] = useState('main');
  const [creating, setCreating] = useState(false);
  const [createError, setCreateError] = useState<string | null>(null);

  // Selected PR detail state
  const [selectedPr, setSelectedPr] = useState<PullRequestResponse | null>(null);
  const [diff, setDiff] = useState<PullRequestDiffResponse | null>(null);
  const [comments, setComments] = useState<PullRequestCommentResponse[]>([]);
  const [loadingDetail, setLoadingDetail] = useState(false);
  const [detailError, setDetailError] = useState<string | null>(null);

  // Merge / close controls
  const [mergeStrategy, setMergeStrategy] = useState<MergeStrategyType>('MERGE_COMMIT');
  const [prActionBusy, setPrActionBusy] = useState(false);
  const [prActionMessage, setPrActionMessage] = useState<string | null>(null);
  const [prActionError, setPrActionError] = useState<string | null>(null);

  // Comment form
  const [commentBody, setCommentBody] = useState('');
  const [postingComment, setPostingComment] = useState(false);

  const loadPullRequests = useCallback(async () => {
    setLoadingList(true);
    setListError(null);
    try {
      const list = await apiClient.listPullRequests(
        rid,
        statusFilter === 'ALL' ? undefined : statusFilter
      );
      setPrs(list);
    } catch (err) {
      setListError(err instanceof Error ? err.message : 'Failed to load pull requests');
    } finally {
      setLoadingList(false);
    }
  }, [rid, statusFilter]);

  useEffect(() => {
    void loadPullRequests();
  }, [loadPullRequests]);

  const openPrDetail = useCallback(
    async (prNumber: number) => {
      setLoadingDetail(true);
      setDetailError(null);
      setPrActionMessage(null);
      setPrActionError(null);
      try {
        const [prData, diffData, commentList] = await Promise.all([
          apiClient.getPullRequest(rid, prNumber),
          apiClient.getPullRequestDiff(rid, prNumber),
          apiClient.listPullRequestComments(rid, prNumber),
        ]);
        setSelectedPr(prData);
        setDiff(diffData);
        setComments(commentList);
      } catch (err) {
        setDetailError(err instanceof Error ? err.message : 'Failed to load pull request details');
      } finally {
        setLoadingDetail(false);
      }
    },
    [rid]
  );

  async function handleCreatePr(e: FormEvent) {
    e.preventDefault();
    setCreating(true);
    setCreateError(null);
    try {
      const created = await apiClient.createPullRequest(rid, {
        title: title.trim(),
        description: description.trim() || undefined,
        sourceRef: sourceRef.trim(),
        sourcePeerId: sourcePeerId.trim() || undefined,
        targetRef: targetRef.trim(),
      });
      setTitle('');
      setDescription('');
      setSourceRef('');
      setSourcePeerId('');
      setShowCreateForm(false);
      await loadPullRequests();
      await openPrDetail(created.prNumber);
    } catch (err) {
      setCreateError(err instanceof Error ? err.message : 'Failed to create pull request');
    } finally {
      setCreating(false);
    }
  }

  async function handleMerge() {
    if (!selectedPr) return;
    setPrActionBusy(true);
    setPrActionMessage(null);
    setPrActionError(null);
    try {
      const updated = await apiClient.mergePullRequest(rid, selectedPr.prNumber, mergeStrategy);
      setSelectedPr(updated);
      setPrActionMessage(`Pull request #${updated.prNumber} merged (${mergeStrategy}).`);
      await loadPullRequests();
    } catch (err) {
      setPrActionError(err instanceof Error ? err.message : 'Merge failed');
    } finally {
      setPrActionBusy(false);
    }
  }

  async function handleClose() {
    if (!selectedPr) return;
    setPrActionBusy(true);
    setPrActionMessage(null);
    setPrActionError(null);
    try {
      const updated = await apiClient.closePullRequest(rid, selectedPr.prNumber);
      setSelectedPr(updated);
      setPrActionMessage(`Pull request #${updated.prNumber} closed.`);
      await loadPullRequests();
    } catch (err) {
      setPrActionError(err instanceof Error ? err.message : 'Close failed');
    } finally {
      setPrActionBusy(false);
    }
  }

  async function handleAddComment(e: FormEvent) {
    e.preventDefault();
    if (!selectedPr || !commentBody.trim()) return;
    setPostingComment(true);
    setPrActionError(null);
    try {
      const created = await apiClient.addPullRequestComment(
        rid,
        selectedPr.prNumber,
        commentBody.trim()
      );
      setComments((prev) => [...prev, created]);
      setCommentBody('');
    } catch (err) {
      setPrActionError(err instanceof Error ? err.message : 'Failed to post comment');
    } finally {
      setPostingComment(false);
    }
  }

  if (selectedPr) {
    return (
      <section className="card stack">
        <div className="row-between">
          <button
            type="button"
            className="btn-secondary"
            onClick={() => {
              setSelectedPr(null);
              setDiff(null);
              setComments([]);
              setDetailError(null);
              setPrActionMessage(null);
              setPrActionError(null);
            }}
          >
            Back to Pull Requests
          </button>
          <span className={statusBadgeClass(selectedPr.status)}>{selectedPr.status}</span>
        </div>

        {loadingDetail && <p className="muted">Loading pull request...</p>}
        {detailError && (
          <div className="alert-error" role="alert">
            {detailError}
          </div>
        )}

        <div>
          <h2>
            #{selectedPr.prNumber} {selectedPr.title}
          </h2>
          <p className="muted small">
            Opened by <strong>{selectedPr.authorUsername}</strong> ·{' '}
            <code>
              {selectedPr.sourcePeerId ? `${selectedPr.sourcePeerId}:` : ''}
              {selectedPr.sourceRef}
            </code>{' '}
            → <code>{selectedPr.targetRef}</code>
          </p>
          {selectedPr.description && <p>{selectedPr.description}</p>}
          {selectedPr.status === 'MERGED' && selectedPr.mergedCommitOid && (
            <p className="small muted">
              Merged by <strong>{selectedPr.mergedBy ?? 'unknown'}</strong> at commit{' '}
              <code>{selectedPr.mergedCommitOid.slice(0, 10)}</code>
            </p>
          )}
        </div>

        {selectedPr.status === 'OPEN' && (
          <div className="controls-bar">
            <label htmlFor="merge-strategy-select" className="small">
              Strategy:
            </label>
            <select
              id="merge-strategy-select"
              value={mergeStrategy}
              onChange={(e) => setMergeStrategy(e.target.value as MergeStrategyType)}
            >
              <option value="MERGE_COMMIT">MERGE_COMMIT</option>
              <option value="FAST_FORWARD">FAST_FORWARD</option>
              <option value="SQUASH">SQUASH</option>
            </select>
            <button type="button" disabled={prActionBusy} onClick={() => void handleMerge()}>
              Merge Pull Request
            </button>
            <button
              type="button"
              className="btn-secondary"
              disabled={prActionBusy}
              onClick={() => void handleClose()}
            >
              Close PR
            </button>
          </div>
        )}

        {prActionMessage && <div className="alert-success">{prActionMessage}</div>}
        {prActionError && (
          <div className="alert-error" role="alert">
            {prActionError}
          </div>
        )}

        {diff && (
          <div className="stack">
            <h3>Commits Ahead ({diff.commits.length})</h3>
            {diff.commits.length === 0 ? (
              <p className="muted">No commits ahead of target.</p>
            ) : (
              <table className="data-table">
                <thead>
                  <tr>
                    <th>Commit</th>
                    <th>Message</th>
                    <th>Author</th>
                  </tr>
                </thead>
                <tbody>
                  {diff.commits.map((c) => (
                    <tr key={c.oid}>
                      <td>
                        <code className="mono">{c.shortOid}</code>
                      </td>
                      <td>{c.shortMessage}</td>
                      <td>{c.authorName}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}

            <h3>Changed Files ({diff.files.length})</h3>
            {diff.files.length === 0 ? (
              <p className="muted">No file changes.</p>
            ) : (
              diff.files.map((file) => {
                const displayPath =
                  file.changeType === 'DELETE' ? file.oldPath : file.newPath || file.oldPath;
                return (
                  <div key={`${file.changeType}-${file.oldPath}-${file.newPath}`} className="diff-file">
                    <div className="diff-file-header">
                      <div>
                        <strong>{displayPath}</strong>{' '}
                        <span className="badge">{file.changeType}</span>
                      </div>
                      <span className="small muted">
                        +{file.additions} / -{file.deletions}
                      </span>
                    </div>
                    {file.binary ? (
                      <p className="muted small" style={{ padding: '10px 12px', margin: 0 }}>
                        Binary file — diff preview unavailable.
                      </p>
                    ) : (
                      <>
                        {file.truncated && (
                          <div className="alert-info">Diff patch was truncated.</div>
                        )}
                        <pre className="diff-patch">
                          <code>{file.patch || '(empty diff)'}</code>
                        </pre>
                      </>
                    )}
                  </div>
                );
              })
            )}
          </div>
        )}

        <div className="stack">
          <h3>Comments ({comments.length})</h3>
          {comments.length === 0 ? (
            <p className="muted">No comments yet.</p>
          ) : (
            comments.map((comment) => (
              <div key={comment.id} className="comment-card stack">
                <div className="row-between small muted">
                  <strong>{comment.authorUsername}</strong>
                  <span>{new Date(comment.createdAt).toLocaleString()}</span>
                </div>
                <div>{comment.body}</div>
              </div>
            ))
          )}

          <form onSubmit={handleAddComment} className="stack">
            <label htmlFor="pr-comment-body">Add a comment</label>
            <textarea
              id="pr-comment-body"
              rows={3}
              value={commentBody}
              onChange={(e) => setCommentBody(e.target.value)}
              placeholder="Write a comment..."
              required
            />
            <div>
              <button type="submit" disabled={postingComment}>
                {postingComment ? 'Posting...' : 'Comment'}
              </button>
            </div>
          </form>
        </div>
      </section>
    );
  }

  return (
    <section className="card stack">
      <div className="row-between">
        <div className="btn-group" role="group" aria-label="Filter pull requests by status">
          {(['ALL', 'OPEN', 'MERGED', 'CLOSED'] as StatusFilter[]).map((status) => (
            <button
              key={status}
              type="button"
              className={statusFilter === status ? '' : 'btn-secondary'}
              onClick={() => setStatusFilter(status)}
            >
              {status}
            </button>
          ))}
        </div>
        <button type="button" onClick={() => setShowCreateForm((v) => !v)}>
          {showCreateForm ? 'Cancel' : 'New Pull Request'}
        </button>
      </div>

      {showCreateForm && (
        <form onSubmit={handleCreatePr} className="card stack">
          <h3>Create Pull Request</h3>
          {createError && (
            <div className="alert-error" role="alert">
              {createError}
            </div>
          )}
          <div className="field">
            <label htmlFor="pr-title">Title</label>
            <input
              id="pr-title"
              value={title}
              onChange={(e) => setTitle(e.target.value)}
              required
            />
          </div>
          <div className="field">
            <label htmlFor="pr-description">Description</label>
            <textarea
              id="pr-description"
              rows={2}
              value={description}
              onChange={(e) => setDescription(e.target.value)}
            />
          </div>
          <div className="controls-bar">
            <div className="field" style={{ flex: 1 }}>
              <label htmlFor="pr-source-ref">Source Ref</label>
              <input
                id="pr-source-ref"
                list="pr-refs-datalist"
                value={sourceRef}
                onChange={(e) => setSourceRef(e.target.value)}
                placeholder="e.g. feature"
                required
              />
            </div>
            <div className="field" style={{ flex: 1 }}>
              <label htmlFor="pr-target-ref">Target Ref</label>
              <input
                id="pr-target-ref"
                list="pr-refs-datalist"
                value={targetRef}
                onChange={(e) => setTargetRef(e.target.value)}
                placeholder="e.g. main"
                required
              />
            </div>
          </div>
          <datalist id="pr-refs-datalist">
            {refs.map((r) => (
              <option key={r.refName} value={r.refName} />
            ))}
          </datalist>
          <div className="field">
            <label htmlFor="pr-source-peer">Source Peer ID (optional, for cross-peer PRs)</label>
            <input
              id="pr-source-peer"
              list="pr-peers-datalist"
              value={sourcePeerId}
              onChange={(e) => setSourcePeerId(e.target.value)}
              placeholder="Leave blank for local branch"
            />
            <datalist id="pr-peers-datalist">
              {peers.map((p) => (
                <option key={p.peerId} value={p.peerId} />
              ))}
            </datalist>
          </div>
          <div>
            <button type="submit" disabled={creating}>
              {creating ? 'Creating...' : 'Create Pull Request'}
            </button>
          </div>
        </form>
      )}

      {listError && (
        <div className="alert-error" role="alert">
          {listError}
        </div>
      )}

      {loadingList ? (
        <p className="muted">Loading pull requests...</p>
      ) : prs.length === 0 ? (
        <p className="muted">No pull requests found.</p>
      ) : (
        <table className="data-table">
          <thead>
            <tr>
              <th>#</th>
              <th>Title</th>
              <th>Status</th>
              <th>Author</th>
              <th>Branches</th>
            </tr>
          </thead>
          <tbody>
            {prs.map((pr) => (
              <tr key={pr.id}>
                <td>#{pr.prNumber}</td>
                <td>
                  <button
                    type="button"
                    className="link-btn"
                    onClick={() => void openPrDetail(pr.prNumber)}
                  >
                    {pr.title}
                  </button>
                </td>
                <td>
                  <span className={statusBadgeClass(pr.status)}>{pr.status}</span>
                </td>
                <td>{pr.authorUsername}</td>
                <td>
                  <code>
                    {pr.sourcePeerId ? `${pr.sourcePeerId.slice(0, 12)}...:` : ''}
                    {pr.sourceRef}
                  </code>{' '}
                  → <code>{pr.targetRef}</code>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
