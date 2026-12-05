export interface ApiError {
  status: number;
  error: string;
  message: string;
  timestamp?: string;
}

export interface AuthTokenResponse {
  token: string;
  tokenType: string;
  username: string;
  expiresIn: number;
}

export interface UserProfileResponse {
  username: string;
  role: string;
  createdAt: string;
}

export interface P2PStatusResponse {
  peerId: string;
  listenAddrs: string[];
  connectedPeers: string[];
}

export interface CreateRepositoryRequest {
  name: string;
  description?: string;
  creatorPeerId: string;
  nonce?: string;
}

export interface RepositoryResponse {
  rid: string;
  name: string;
  description: string | null;
  creatorPeerId: string;
  ownerUsername: string | null;
  allowForcePush: boolean;
  identityDocumentJson: string;
  createdAt: string;
  updatedAt: string;
}

export interface GitRefInfo {
  peerId: string | null;
  refName: string;
  objectId: string;
}

export interface CommitInfo {
  oid: string;
  shortOid: string;
  shortMessage: string;
  fullMessage: string;
  authorName: string;
  authorEmail: string;
  commitTime: string;
  parentOids: string[];
}

export interface TreeEntryInfo {
  name: string;
  path: string;
  type: 'TREE' | 'BLOB';
  oid: string;
  size: number;
}

export interface BlobContentInfo {
  path: string;
  oid: string;
  size: number;
  binary: boolean;
  truncated: boolean;
  content: string | null;
}

export interface RepositoryPeerInfo {
  peerId: string;
  refsDigest: string | null;
  lastSigrefTimestamp: number | null;
  lastSyncedAt: string | null;
  hasLocalNamespace: boolean;
}

export interface CollaboratorResponse {
  username: string;
  role: string;
  addedBy: string;
  createdAt: string;
}

export interface RepositorySettingsResponse {
  rid: string;
  allowForcePush: boolean;
}

export interface AnnounceResult {
  rid: string;
  peerId: string;
  refsDigest: string;
  refCount: number;
}

export interface SyncResult {
  rid: string;
  syncedPeers: string[];
  refsUpdated: number;
}

export type MergeStrategyType = 'MERGE_COMMIT' | 'FAST_FORWARD' | 'SQUASH';

export type PullRequestStatus = 'OPEN' | 'MERGED' | 'CLOSED';

export interface CreatePullRequestRequest {
  title: string;
  description?: string;
  sourceRef: string;
  sourcePeerId?: string;
  targetRef: string;
}

export interface PullRequestResponse {
  id: string;
  rid: string;
  prNumber: number;
  title: string;
  description: string | null;
  authorUsername: string;
  sourceRef: string;
  sourcePeerId: string | null;
  targetRef: string;
  status: PullRequestStatus;
  mergedBy: string | null;
  mergedCommitOid: string | null;
  createdAt: string;
  updatedAt: string;
  mergedAt: string | null;
}

export interface DiffFileEntry {
  oldPath: string;
  newPath: string;
  changeType: string;
  additions: number;
  deletions: number;
  binary: boolean;
  truncated: boolean;
  patch: string;
}

export interface PullRequestDiffResponse {
  prNumber: number;
  baseOid: string | null;
  sourceOid: string;
  targetOid: string;
  commits: CommitInfo[];
  files: DiffFileEntry[];
}

export interface PullRequestCommentResponse {
  id: string;
  authorUsername: string;
  body: string;
  createdAt: string;
}
