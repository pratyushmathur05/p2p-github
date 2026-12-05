ALTER TABLE repositories
    ADD COLUMN allow_force_push BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE repository_collaborators (
    id UUID PRIMARY KEY,
    rid VARCHAR(64) NOT NULL REFERENCES repositories(rid) ON DELETE CASCADE,
    username VARCHAR(64) NOT NULL,
    role VARCHAR(32) NOT NULL,
    added_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_repo_collaborators_rid_username UNIQUE (rid, username)
);

CREATE INDEX idx_repo_collaborators_rid ON repository_collaborators (rid);
CREATE INDEX idx_repo_collaborators_username ON repository_collaborators (username);
