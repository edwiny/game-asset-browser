-- Content identity. Each file's SHA-256 lets an asset keep its asset_key (and with it the tags, likes,
-- vendor history and board entries stored against that key) when its files are moved, renamed or
-- regrouped. Filled in by the next scan; size + mtime decide when a stored hash is still valid.
ALTER TABLE file ADD COLUMN sha256 TEXT;
CREATE INDEX file_sha256 ON file (sha256);
