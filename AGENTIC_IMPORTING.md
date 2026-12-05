# Agentic importing: structuring newly imported packs

Guidance for an AI agent that puts a newly bought or downloaded asset pack (bundle) into the library,
so that the asset browser reads it as one well-named collection with the right license.

## 1. The target shape

Each root has a layout pattern in `config.toml`. The default is:

```
<root>/{source}/{category}/{collection}/**
D:\GameAssets\itch\audio\zombie-sound-pack\...
```

| Level | Meaning | Becomes | Use |
|---|---|---|---|
| `{source}` | Where the pack came from: a store or vendor (`itch`, `gmd`, `bundles`) | The source, with an optional `default_license` in `config.toml` | One folder per store, lowercase, no spaces |
| `{category}` | Broad kind of content | A `path` tag on every asset in the pack | Reuse an existing one: `2d`, `audio`, `gui`, `kits`. Add a new one only when none fits |
| `{collection}` | One pack | The collection: its name and its license | The vendor's product name, as published |
| `**` | Pack contents | Assets; inner folder names become each asset's context and are searchable | Leave as the vendor shipped it, apart from the clean-ups below |

The scanner maps folders to these levels by depth only. A pack placed one level too high or too low
is misread: in `itch/<pack>/<subfolder>/`, the pack is taken as the category and each
subfolder becomes a separate collection. Put every pack exactly at `{source}/{category}/{collection}`.

## 2. Workflow

1. **Inspect before moving.** List the pack's folder tree, file counts by extension, and any
   documentation (EULA, readme, metadata CSV or XLSX, PDF sound lists).
2. **Read the pack's own metadata.** It usually settles naming and classification better than
   guessing:
   - Sound libraries often use **UCS** (Universal Category System) filenames such as
     `GOREBone_Break Bone 01_ABC.wav`. The file name starts with a CatID: a category code of capital
     letters (`FGHT`, `GORE`, `SCI`, `VOX`, `WHSH`, ...) followed by a SubCategory (`Bone`, `Weap`, `Efrt`). Spreadsheets shipped with the pack often have
     `UCS Category` and `UCS SubCategory` columns; prefer those over your own reading of the code.
   - Metadata CSVs (often called `Metadata.csv`) carry per-file descriptions and keywords.
3. **Write a dry-run plan first.** Produce a table of `source path → target path` with a reason and a
   confidence flag for each file. List collisions (two files to one target, or a target that
   already exists), files you could not place, and anything that looks like junk. Move nothing yet.
4. **Get a human to review the plan.** Moving a user's library is their decision. Present the counts,
   the flagged rows and the open questions, and wait for an explicit go-ahead.
5. **Move, don't copy or delete.** Use moves within the same drive. Keep a log of every move
   (`from → to`) so it can be undone. Never delete files: put suspected junk in a separate folder
   and ask.
6. **Rescan and verify.** Run the `rescan` MCP tool, wait for `scan_status` to go idle, then check
   `list_collections` for the source: one collection per pack, sensible names, no unexpected
   `(loose files)` collections, and a license status other than `unknown` where the pack ships a license.

## 3. Rules of thumb

**Keep a pack in one collection.** The collection is where the license and pack name live. Don't
spread one pack across several category folders: each copy becomes a separate collection with the same
name. If finer classification helps (for example UCS categories in a large SFX pack), put it in
folders *inside* the pack: `itch/audio/Sci-Fi Weapons Vol 1/WEAPONS/...`. Inner folders
become each asset's context and are searchable.

**Name the collection folder after the product.** Use the vendor's pack name (`Sci-Fi Weapons Vol 1`,
`Studio Name - Cinematic Fights`). Avoid generic names at collection level such as
`Sound Effects`, `Assets`, `PNG`, `SFX`, `Audio`. If the vendor shipped a single wrapper folder carrying
the real name (`rpgmonstersvol2/RPG Monsters Vol 2/`), you can leave it: the
scanner takes a wrapper folder's name when it is more descriptive.

**Put documentation in the source's `docs/` folder.** Non-asset files (EULAs, readmes, thank-you notes,
metadata sheets, sound lists, store shortcuts, cover art) go in `<source>/docs/<collection folder name>/`:

```
D:\GameAssets\itch\docs\Sci-Fi Weapons Vol 1\Sound List (UCS).pdf
D:\GameAssets\itch\docs\Studio Name - Cinematic Fights\Documentation\EULA.pdf
```

`docs/` is not indexed, but license files in `docs/<name>/` still license every collection that has a
folder called `<name>` in its path. Keep license files recognisable by name (`LICENSE`, `EULA`,
`License.txt`, `readme`) and no more than three folders deep under `docs/<name>/`, or detection will
miss them. A license file inside the pack itself still takes priority. Only the `docs` folder directly
under the source is special; a `docs` folder inside a pack is ordinary content.

**Leave format and size folders alone.** Folders such as `wav/`, `ogg/`, `PNG/`, `@2x/`, `x1/`,
`pictures640x/`, `icon (80 x 80)/`, `Greyscale/` are read as *variants* of one asset (the browser
prefers OGG for audio and the largest PNG for images). Flattening them creates duplicate assets.

**Keep animation frames together.** Three or more numbered frames in one folder (`Idle/Idle_000.png` ...)
become a single animation when the folder or stem names an action (`Idle`, `Walk`, `Attack`, ...) or the
folder name contains `sequence`, `frames` or `anim`. Don't rename frames or split a run across folders.

**Keep sidecar files next to their media.** `Character_01.atlas.txt` or `Character_01.json` beside
`Character_01.png` attach to it as companions and are copied with it when vendored.

**Extract archives first.** Files sitting directly in the root (such as a downloaded `.zip`) are not
indexed at all, and a zip inside a pack is listed as an `archive` asset but never opened. Extract the
pack into its target folder, then move the archive out of the library or ask whether to keep it.

**Clear out junk, don't index it.** The scanner already ignores `__MACOSX/`, `.DS_Store`, `Thumbs.db`,
`desktop.ini`, `*.meta`, `*.import`, `~$*` and `._*`. Other leftovers (for example extensionless
`tempFile…` files) should be flagged in the plan.

## 4. What moving does to tags, likes and boards

Assets are identified by file **content** (SHA-256), not path. After a move, the next scan matches each
asset to its previous key, so human tags, likes, vendor history and board entries stay attached.
Bear in mind:

- **Move or edit, not both at once.** An asset is matched by an unchanged path *or* unchanged content.
  A file that is moved *and* re-encoded (for example WAV to OGG in place of the original) in the same
  step looks like a new asset. Move first, rescan, then edit.
- **Identical files in two places stay separate assets.** They get keys `sha256:<hash>` and
  `sha256:<hash>~2`. Delete true duplicates only with the user's approval.
- **Unreadable files keep their old key.** A file that cannot be hashed (locked, permissions) is
  matched by path only.

## 5. After the import

- **Licenses.** Check the collection's license status. For a store whose packs share one license and
  ship no license file, suggest a `default_license` for the source in `config.toml`, and let the user
  add it. Where a license file is present but non-standard, use `read_license` and `suggest_license`.
  A suggestion never overrides a human decision.
- **Classification.** New assets show as `is:unclassified`. Use `next_unclassified`, look at the
  previews, and `classify_assets` with a category from `list_tags`. Humans review AI classifications.
- **Report back.** Summarise what moved (counts per collection), what was flagged, and the location
  of the move log.
