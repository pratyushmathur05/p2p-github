CREATE TABLE repositories (
    rid VARCHAR(64) PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    description TEXT,
    creator_peer_id VARCHAR(128) NOT NULL,
    identity_document_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_repositories_creator_peer_id ON repositories (creator_peer_id);
CREATE INDEX idx_repositories_name ON repositories (name);
