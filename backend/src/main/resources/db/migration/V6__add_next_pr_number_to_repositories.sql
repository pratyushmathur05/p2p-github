ALTER TABLE repositories
    ADD COLUMN next_pr_number INT NOT NULL DEFAULT 1;

UPDATE repositories
SET next_pr_number = COALESCE(
    (SELECT MAX(pr_number) FROM pull_requests WHERE pull_requests.rid = repositories.rid),
    0
) + 1;
