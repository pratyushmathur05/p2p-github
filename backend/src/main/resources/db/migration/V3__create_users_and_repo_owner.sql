CREATE TABLE users (
    id UUID PRIMARY KEY,
    username VARCHAR(64) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

ALTER TABLE repositories
    ADD COLUMN owner_username VARCHAR(64);

CREATE INDEX idx_repositories_owner_username ON repositories (owner_username);
