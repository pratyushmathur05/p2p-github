CREATE TABLE repository_peers (
    id UUID PRIMARY KEY,
    rid VARCHAR(64) NOT NULL REFERENCES repositories(rid) ON DELETE CASCADE,
    peer_id VARCHAR(128) NOT NULL,
    refs_digest VARCHAR(64) NOT NULL,
    sigref_json TEXT NOT NULL,
    last_synced_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_repository_peers_rid_peer UNIQUE (rid, peer_id)
);

CREATE INDEX idx_repository_peers_rid ON repository_peers (rid);
CREATE INDEX idx_repository_peers_peer_id ON repository_peers (peer_id);
