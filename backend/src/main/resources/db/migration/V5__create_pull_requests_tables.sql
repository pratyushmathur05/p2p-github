CREATE TABLE pull_requests (
    id UUID PRIMARY KEY,
    rid VARCHAR(64) NOT NULL REFERENCES repositories(rid) ON DELETE CASCADE,
    pr_number INT NOT NULL,
    title VARCHAR(200) NOT NULL,
    description TEXT,
    author_username VARCHAR(64) NOT NULL,
    source_ref VARCHAR(255) NOT NULL,
    source_peer_id VARCHAR(128),
    target_ref VARCHAR(255) NOT NULL,
    status VARCHAR(16) NOT NULL,
    merged_by VARCHAR(64),
    merged_commit_oid VARCHAR(40),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    merged_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_pull_requests_rid_number UNIQUE (rid, pr_number)
);

CREATE INDEX idx_pull_requests_rid_status ON pull_requests (rid, status);

CREATE TABLE pull_request_comments (
    id UUID PRIMARY KEY,
    pull_request_id UUID NOT NULL REFERENCES pull_requests(id) ON DELETE CASCADE,
    author_username VARCHAR(64) NOT NULL,
    body TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_pr_comments_pr_id ON pull_request_comments (pull_request_id);
