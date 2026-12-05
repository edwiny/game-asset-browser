-- Milestones 2 and 3: licenses, collection renames, tags and classification.

ALTER TABLE collection ADD COLUMN name_override TEXT;
ALTER TABLE collection ADD COLUMN license_record_id INTEGER;
-- confirmed | detected | review | suggested | default | unknown
ALTER TABLE collection ADD COLUMN license_status TEXT NOT NULL DEFAULT 'unknown';

ALTER TABLE asset ADD COLUMN category_origin TEXT;      -- human | ai
ALTER TABLE asset ADD COLUMN description_origin TEXT;   -- human | ai
ALTER TABLE asset ADD COLUMN ai_pending INTEGER NOT NULL DEFAULT 0;
ALTER TABLE asset ADD COLUMN classified_at INTEGER;
ALTER TABLE asset ADD COLUMN tags_text TEXT NOT NULL DEFAULT '';

-- One row per (scope, origin). Scope is a source (store default) or a collection.
CREATE TABLE license_record (
    id                   INTEGER PRIMARY KEY,
    source_id            INTEGER REFERENCES source (id),
    collection_id        INTEGER REFERENCES collection (id),
    origin               TEXT    NOT NULL,   -- store | detected | human | ai
    spdx                 TEXT    NOT NULL,
    name                 TEXT,
    url                  TEXT,
    commercial_ok        INTEGER,
    modification_ok      INTEGER,
    attribution_required INTEGER,
    attribution_text     TEXT,
    no_redistribution    INTEGER,
    no_extraction        INTEGER,
    no_logo_use          INTEGER,
    no_nft               INTEGER,
    source_file          TEXT,               -- absolute path of the license file it came from
    excerpt              TEXT,
    confidence           REAL,
    rationale            TEXT,
    actor                TEXT,
    created_at           INTEGER NOT NULL
);
CREATE INDEX license_record_collection ON license_record (collection_id, origin);
CREATE INDEX license_record_source ON license_record (source_id, origin);

CREATE TABLE tag (
    id   INTEGER PRIMARY KEY,
    name TEXT NOT NULL UNIQUE
);

-- Keyed by asset_key so tags survive rescans. The human row doubles as a rejection (rejected = 1).
CREATE TABLE tag_assignment (
    asset_key  TEXT    NOT NULL,
    tag_id     INTEGER NOT NULL REFERENCES tag (id),
    origin     TEXT    NOT NULL,             -- path | ai | human
    rejected   INTEGER NOT NULL DEFAULT 0,
    confidence REAL,
    actor      TEXT,
    created_at INTEGER NOT NULL,
    PRIMARY KEY (asset_key, tag_id, origin)
);
CREATE INDEX tag_assignment_tag ON tag_assignment (tag_id);

-- Tags currently in effect: not rejected by a human; best origin wins (human 0 < ai 1 < path 2).
CREATE VIEW effective_tag AS
SELECT ta.asset_key,
       ta.tag_id,
       MIN(CASE ta.origin WHEN 'human' THEN 0 WHEN 'ai' THEN 1 ELSE 2 END) AS origin_rank,
       MAX(ta.confidence) AS confidence
FROM tag_assignment ta
WHERE ta.rejected = 0
  AND NOT EXISTS (SELECT 1 FROM tag_assignment r
                  WHERE r.asset_key = ta.asset_key AND r.tag_id = ta.tag_id AND r.origin = 'human' AND r.rejected = 1)
GROUP BY ta.asset_key, ta.tag_id;
