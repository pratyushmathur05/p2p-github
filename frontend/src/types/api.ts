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
