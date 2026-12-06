import type {
  AnnounceResult,
  ApiError,
  AuthTokenResponse,
  BlobContentInfo,
  CollaboratorResponse,
  CommitInfo,
  CreatePullRequestRequest,
  CreateRepositoryRequest,
  GitRefInfo,
  MergeStrategyType,
  P2PStatusResponse,
  PullRequestCommentResponse,
  PullRequestDiffResponse,
  PullRequestResponse,
  RepositoryPeerInfo,
  RepositoryResponse,
  RepositorySettingsResponse,
  SyncResult,
  TreeEntryInfo,
  UserProfileResponse,
} from '../types/api';

export const TOKEN_STORAGE_KEY = 'peerforge_token';

export const API_BASE_URL: string = (
  import.meta.env.VITE_API_BASE_URL ||
  (typeof window !== 'undefined' &&
  import.meta.env.MODE !== 'test' &&
  window.location?.origin?.startsWith('http') &&
  window.location.port !== '5173'
    ? window.location.origin
    : 'http://localhost:8080')
).replace(/\/+$/, '');

export class ApiClientError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.name = 'ApiClientError';
    this.status = status;
  }
}

type UnauthorizedListener = () => void;
let unauthorizedListener: UnauthorizedListener | null = null;

export function setUnauthorizedListener(listener: UnauthorizedListener | null): void {
  unauthorizedListener = listener;
}

export function getStoredToken(): string | null {
  try {
    return localStorage.getItem(TOKEN_STORAGE_KEY);
  } catch {
    return null;
  }
}

export function setStoredToken(token: string | null): void {
  try {
    if (token) {
      localStorage.setItem(TOKEN_STORAGE_KEY, token);
    } else {
      localStorage.removeItem(TOKEN_STORAGE_KEY);
    }
  } catch {
    // Ignore storage errors in restricted environments.
  }
}

function buildQuery(params: Record<string, string | number | undefined | null>): string {
  const sp = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== '') {
      sp.set(key, String(value));
    }
  }
  const qs = sp.toString();
  return qs ? `?${qs}` : '';
}

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const token = getStoredToken();
  const headers = new Headers(init.headers);
  headers.set('Accept', 'application/json');
  if (init.body !== undefined && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  let response: Response;
  try {
    response = await fetch(`${API_BASE_URL}${path}`, {
      ...init,
      headers,
    });
  } catch (err) {
    const msg = err instanceof Error ? err.message : 'Network error';
    throw new ApiClientError(0, `Unable to reach PeerForge backend (${msg})`);
  }

  const text = await response.text();
  if (!response.ok) {
    let message = `HTTP ${response.status} ${response.statusText}`.trim();
    if (text) {
      try {
        const parsed = JSON.parse(text) as Partial<ApiError>;
        if (parsed.message) {
          message = parsed.message;
        } else if (parsed.error) {
          message = parsed.error;
        }
      } catch {
        message = text;
      }
    }

    const isAuthAttempt =
      path === '/api/v1/auth/login' || path === '/api/v1/auth/register';
    if (response.status === 401 && !isAuthAttempt) {
      setStoredToken(null);
      if (unauthorizedListener) {
        unauthorizedListener();
      }
    }

    throw new ApiClientError(response.status, message);
  }

  if (response.status === 204 || !text) {
    return undefined as T;
  }
  return JSON.parse(text) as T;
}

export const apiClient = {
  register(username: string, password: string): Promise<UserProfileResponse> {
    return request<UserProfileResponse>('/api/v1/auth/register', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    });
  },

  login(username: string, password: string): Promise<AuthTokenResponse> {
    return request<AuthTokenResponse>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    });
  },

  me(): Promise<UserProfileResponse> {
    return request<UserProfileResponse>('/api/v1/auth/me');
  },

  getP2PStatus(): Promise<P2PStatusResponse> {
    return request<P2PStatusResponse>('/api/v1/p2p/status');
  },

  listRepositories(): Promise<RepositoryResponse[]> {
    return request<RepositoryResponse[]>('/api/v1/repositories');
  },

  getRepository(rid: string): Promise<RepositoryResponse> {
    return request<RepositoryResponse>(`/api/v1/repositories/${encodeURIComponent(rid)}`);
  },

  createRepository(body: CreateRepositoryRequest): Promise<RepositoryResponse> {
    return request<RepositoryResponse>('/api/v1/repositories', {
      method: 'POST',
      body: JSON.stringify(body),
    });
  },

  listRefs(rid: string, peerId?: string): Promise<GitRefInfo[]> {
    return request<GitRefInfo[]>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/refs${buildQuery({ peerId })}`
    );
  },

  listCommits(
    rid: string,
    params: { ref?: string; peerId?: string; limit?: number; offset?: number } = {}
  ): Promise<CommitInfo[]> {
    return request<CommitInfo[]>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/commits${buildQuery(params)}`
    );
  },

  listTree(
    rid: string,
    params: { ref?: string; peerId?: string; path?: string } = {}
  ): Promise<TreeEntryInfo[]> {
    return request<TreeEntryInfo[]>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/tree${buildQuery(params)}`
    );
  },

  getBlob(
    rid: string,
    params: { ref?: string; peerId?: string; path: string }
  ): Promise<BlobContentInfo> {
    return request<BlobContentInfo>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/blob${buildQuery(params)}`
    );
  },

  listPeers(rid: string): Promise<RepositoryPeerInfo[]> {
    return request<RepositoryPeerInfo[]>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/peers`
    );
  },

  announceRepository(rid: string): Promise<AnnounceResult> {
    return request<AnnounceResult>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/announce`,
      { method: 'POST' }
    );
  },

  syncRepository(rid: string, peerId?: string): Promise<SyncResult> {
    return request<SyncResult>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/sync${buildQuery({ peerId })}`,
      { method: 'POST' }
    );
  },

  listCollaborators(rid: string): Promise<CollaboratorResponse[]> {
    return request<CollaboratorResponse[]>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/collaborators`
    );
  },

  addCollaborator(rid: string, username: string): Promise<CollaboratorResponse> {
    return request<CollaboratorResponse>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/collaborators`,
      {
        method: 'POST',
        body: JSON.stringify({ username }),
      }
    );
  },

  removeCollaborator(rid: string, username: string): Promise<void> {
    return request<void>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/collaborators/${encodeURIComponent(username)}`,
      { method: 'DELETE' }
    );
  },

  updateSettings(rid: string, allowForcePush: boolean): Promise<RepositorySettingsResponse> {
    return request<RepositorySettingsResponse>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/settings`,
      {
        method: 'PATCH',
        body: JSON.stringify({ allowForcePush }),
      }
    );
  },

  listPullRequests(rid: string, status?: string): Promise<PullRequestResponse[]> {
    return request<PullRequestResponse[]>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/pulls${buildQuery({ status })}`
    );
  },

  createPullRequest(
    rid: string,
    body: CreatePullRequestRequest
  ): Promise<PullRequestResponse> {
    return request<PullRequestResponse>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/pulls`,
      {
        method: 'POST',
        body: JSON.stringify(body),
      }
    );
  },

  getPullRequest(rid: string, prNumber: number): Promise<PullRequestResponse> {
    return request<PullRequestResponse>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/pulls/${prNumber}`
    );
  },

  getPullRequestDiff(rid: string, prNumber: number): Promise<PullRequestDiffResponse> {
    return request<PullRequestDiffResponse>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/pulls/${prNumber}/diff`
    );
  },

  mergePullRequest(
    rid: string,
    prNumber: number,
    strategy: MergeStrategyType = 'MERGE_COMMIT'
  ): Promise<PullRequestResponse> {
    return request<PullRequestResponse>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/pulls/${prNumber}/merge`,
      {
        method: 'POST',
        body: JSON.stringify({ strategy }),
      }
    );
  },

  closePullRequest(rid: string, prNumber: number): Promise<PullRequestResponse> {
    return request<PullRequestResponse>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/pulls/${prNumber}/close`,
      { method: 'POST' }
    );
  },

  listPullRequestComments(
    rid: string,
    prNumber: number
  ): Promise<PullRequestCommentResponse[]> {
    return request<PullRequestCommentResponse[]>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/pulls/${prNumber}/comments`
    );
  },

  addPullRequestComment(
    rid: string,
    prNumber: number,
    body: string
  ): Promise<PullRequestCommentResponse> {
    return request<PullRequestCommentResponse>(
      `/api/v1/repositories/${encodeURIComponent(rid)}/pulls/${prNumber}/comments`,
      {
        method: 'POST',
        body: JSON.stringify({ body }),
      }
    );
  },
};
