-- Boards: named, hand-curated lists of assets ("Project Raiders - candidates").
-- Human data: items are keyed by asset_key so they survive rescans and regrouping.

CREATE TABLE board (
    id          INTEGER PRIMARY KEY,
    name        TEXT    NOT NULL UNIQUE COLLATE NOCASE,
    description TEXT,
    created_by  TEXT    NOT NULL DEFAULT 'human',  -- human | ai
    created_at  INTEGER NOT NULL,
    updated_at  INTEGER NOT NULL
);

CREATE TABLE board_item (
    board_id  INTEGER NOT NULL REFERENCES board (id) ON DELETE CASCADE,
    asset_key TEXT    NOT NULL,
    position  INTEGER NOT NULL,                   -- insertion order within the board
    note      TEXT,
    added_by  TEXT    NOT NULL DEFAULT 'human',   -- human | ai
    added_at  INTEGER NOT NULL,
    PRIMARY KEY (board_id, asset_key)
);
CREATE INDEX board_item_asset ON board_item (asset_key);
