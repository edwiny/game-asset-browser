-- Milestone 1 schema. Human data (like_event, vendor_event) is keyed by asset_key so it survives
-- regrouping and rescans; everything else can be rebuilt from the filesystem.

CREATE TABLE source (
    id              INTEGER PRIMARY KEY,
    key             TEXT    NOT NULL UNIQUE,
    name            TEXT    NOT NULL,
    root_path       TEXT    NOT NULL,
    default_license TEXT,
    missing         INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE collection (
    id             INTEGER PRIMARY KEY,
    source_id      INTEGER NOT NULL REFERENCES source (id),
    rel_path       TEXT    NOT NULL,           -- relative to the source folder, '/' separated
    name           TEXT    NOT NULL,
    category       TEXT,
    asset_count    INTEGER NOT NULL DEFAULT 0,
    likes          INTEGER NOT NULL DEFAULT 0,
    boost          REAL    NOT NULL DEFAULT 1,
    missing        INTEGER NOT NULL DEFAULT 0,
    last_seen_scan INTEGER,
    UNIQUE (source_id, rel_path)
);

CREATE TABLE asset (
    id                INTEGER PRIMARY KEY,
    asset_key         TEXT    NOT NULL UNIQUE,
    collection_id     INTEGER NOT NULL REFERENCES collection (id),
    kind              TEXT    NOT NULL,        -- image|animation|audio|font|vector|source|model|doc|archive|other
    name              TEXT    NOT NULL,
    context           TEXT    NOT NULL DEFAULT '', -- meaningful folder path inside the pack
    category          TEXT,
    description       TEXT,
    preferred_file_id INTEGER,
    frame_count       INTEGER NOT NULL DEFAULT 1,
    variant_count     INTEGER NOT NULL DEFAULT 1,
    width             INTEGER,
    height            INTEGER,
    duration_ms       INTEGER,
    likes             INTEGER NOT NULL DEFAULT 0,
    times_vendored    INTEGER NOT NULL DEFAULT 0,
    last_liked_at     INTEGER,
    boost             REAL    NOT NULL DEFAULT 1,
    hidden            INTEGER NOT NULL DEFAULT 0,
    missing           INTEGER NOT NULL DEFAULT 0,
    first_seen_scan   INTEGER,
    last_seen_scan    INTEGER
);
CREATE INDEX asset_collection ON asset (collection_id);
CREATE INDEX asset_kind ON asset (kind);

CREATE TABLE file (
    id             INTEGER PRIMARY KEY,
    source_id      INTEGER NOT NULL REFERENCES source (id),
    asset_id       INTEGER REFERENCES asset (id),
    rel_path       TEXT    NOT NULL,           -- relative to the source folder, '/' separated
    ext            TEXT    NOT NULL,
    role           TEXT    NOT NULL,           -- variant|frame|companion
    variant        TEXT    NOT NULL DEFAULT '', -- stripped format/size/tone folders, e.g. "ogg" or "pictures640x normal base"
    frame_index    INTEGER,
    size           INTEGER NOT NULL,
    mtime          INTEGER NOT NULL,
    width          INTEGER,
    height         INTEGER,
    duration_ms    INTEGER,
    sample_rate    INTEGER,
    channels       INTEGER,
    meta_mtime     INTEGER,                    -- mtime at which metadata was extracted
    missing        INTEGER NOT NULL DEFAULT 0,
    last_seen_scan INTEGER,
    UNIQUE (source_id, rel_path)
);
CREATE INDEX file_asset ON file (asset_id);

CREATE TABLE like_event (
    id         INTEGER PRIMARY KEY,
    asset_key  TEXT    NOT NULL,
    delta      INTEGER NOT NULL,
    actor      TEXT    NOT NULL,
    query      TEXT,
    created_at INTEGER NOT NULL
);
CREATE INDEX like_event_asset ON like_event (asset_key);

CREATE TABLE vendor_event (
    id         INTEGER PRIMARY KEY,
    asset_key  TEXT    NOT NULL,
    created_at INTEGER NOT NULL
);
CREATE INDEX vendor_event_asset ON vendor_event (asset_key);

CREATE TABLE scan_run (
    id          INTEGER PRIMARY KEY,
    started_at  INTEGER NOT NULL,
    finished_at INTEGER,
    files_seen  INTEGER,
    assets      INTEGER,
    added       INTEGER,
    changed     INTEGER,
    missing     INTEGER,
    errors      TEXT
);

CREATE VIRTUAL TABLE asset_fts USING fts5(
    name, tags, description, collection, path_tokens,
    tokenize = 'porter unicode61 remove_diacritics 2'
);
