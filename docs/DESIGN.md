# Game Asset Browser — Design

Status: draft v1 (2026-11-15)

A local tool for scanning game asset bundles on disk, indexing them, and
browsing, previewing, tagging, ranking and vendoring them into game projects.
People use it through a web UI. AI agents use it through MCP.

---

## 1. Goals and non-goals

**Goals**

- Scan one or more library roots (such as `D:\GameAssets`) incrementally and keep a search index of every asset.
- Organise assets into **sources** and **collections** (packs) inferred from the folder tree, and infer each collection's **license**.
- Let people *and* AI agents tag and classify assets, recording who applied each tag.
- Let people **like** assets. Likes push assets up in search results, with diminishing returns.
- Preview images (many formats), animations and audio directly in the UI.
- Get an asset into a project in one click: a **Vendor** button copies a PowerShell snippet that you run from the project folder.
- Offer an MCP interface with the same capabilities, so an agent working in a game project can find, inspect, classify and vendor assets.

**Non-goals (v1)**

- Multiple users, accounts, or network exposure. It is a single-user tool bound to localhost.
- Editing or converting asset files in place. The library is treated as **read-only**.
- 3D model preview and engine-specific import (Unity/Godot metadata). Section 15 lists these as later work.

---

## 2. What asset libraries look like

A typical library of bought and downloaded packs has the traits below. Several decisions later in this document follow directly from them.

| Trait | Typical examples | Design consequence |
|---|---|---|
| Layout is `<store>/<category>/<pack>/…` | `itch/audio/zombie-sounds`, `bundles/2d/forest-tiles`, `2d/tilesets/pixel-platformer` | Collections are detected with a **layout pattern** per root. Store becomes the Source, category becomes a tag, pack becomes a Collection. |
| Large, uneven packs | Tens of thousands of files across dozens of packs; one pack alone can hold 20k files | Phased background scan. The UI must use virtualised lists. |
| Mac archive junk | Thousands of files under `__MACOSX`, plus `.DS_Store` | Default ignore rules. |
| **The same asset ships in many variants** | wav + ogg copies of every SFX; ogg + m4a for music; portraits in 128/192/256/384/512/640 px × Base/Greyscale/Negative; icons in several sizes | **Variant grouping**: one *logical asset* holds many *files*. Without it, search results are flooded with near-duplicates. |
| **Animation frame sequences** | `PNG Sequences/Idle/Idle_000..029.png`, often most of a character pack's files | **Sequence grouping**: a frame run becomes one animated asset. |
| Source/authoring files | `.eps`, `.psd`, `.ai`, `.aseprite`, `.cdr`, plus Spine/Spriter/Effekseer projects | These are attached as variants (role `source`). PSD and Aseprite get thumbnails; the others are indexed but not previewed in v1. |
| Uninformative filenames | `tile_0000.png`, `393.png`, `People11_0008.png` | Filename search alone is weak, so path tokens, AI descriptions and vision-based classification matter a lot. |
| **Licenses are rarely in the pack** | Most packs ship no license file; the store's terms apply instead. Those that do often use PDF or RTF EULAs. | Licenses inherit: asset → collection → **source default**. Licenses can be read from PDF and RTF. A "needs review" state exists. |
| Custom licenses forbid redistribution | "no redistribution … other than as part of the Media Product" | Licenses have a `no_redistribution` flag. Vendoring warns about it, because a public game repo counts as redistribution. |
| Non-ASCII paths | `icon (80 Х 80)` uses a Cyrillic **Х** | Tokenise with Unicode case folding. Generate snippets that work in Windows PowerShell 5.1 (section 10). |
| Ugly pack folder names | `artistnamerpgmonsters_vol2`; the inner folder is often the readable name (`RPG Monsters Vol 2`) | Pick a display name heuristically; the user can rename it. |
| Zip files next to their extracted folders | `musicpack.zip` sits beside the extracted directory | Skip zip files in v1 and record them as "archive, not indexed". Zip-as-folder support comes later. |
| Sidecar metadata | `Tilesheet (Tiles).txt` (tile size and spacing), Spine `.atlas.txt`, Tiled `.tmx` and `.tsx` | Companion files are attached to the asset and parsed when the format is known (tile size → tileset preview grid). |

---

## 3. Architecture

One Kotlin/JVM process (`serve`) owns the database and exposes three thin adapters (REST, the web UI, and MCP) over a shared service layer.

```mermaid
flowchart LR
  subgraph Process["asset-browser serve (localhost:7420)"]
    direction TB
    REST["REST API /api/*"] --> SVC
    UI["Static web UI /"] -.calls.-> REST
    MCP["MCP (Streamable HTTP) /mcp"] --> SVC
    SVC["Service layer<br/>Assets · Collections · Tags · Likes · Licenses · Vendor · Search"]
    SVC --> DB[("SQLite + FTS5<br/>assets.db")]
    SVC --> MEDIA["Media service<br/>thumbnails · transcodes · waveforms"]
    MEDIA --> CACHE[("Cache dir<br/>thumbs/ previews/ peaks/")]
    SCAN["Scanner<br/>walk → group → extract → detect"] --> DB
    SCAN --> MEDIA
  end
  FS[["Library roots (read-only)"]] --> SCAN
  FS --> MEDIA
  Browser((Browser)) --> UI
  Agent((AI agent<br/>Claude Code etc.)) --> MCP
```

**Why a local web app, not a desktop GUI.** Browsers already decode PNG, JPEG, GIF, WebP, AVIF, BMP, ICO, SVG, WAV, OGG, MP3, M4A/AAC, FLAC and Opus, and handle fonts and animation. That covers the vast majority of files in a typical asset library at no cost. The server only converts the leftovers (PSD, TGA, Aseprite, and so on) to PNG.

**Why MCP over HTTP from the same process.** Agents and the UI share one live database and one scanner, with no lock contention. Claude Code connects with:

```
claude mcp add --transport http assets http://127.0.0.1:7420/mcp
```

A `mcp` stdio subcommand acts as a fallback for clients that only support stdio. It opens the same database in WAL mode and never runs scans.

### Tech stack

| Concern | Choice | Notes |
|---|---|---|
| Language/runtime | Kotlin 2.4, JVM 21 (existing project) | Virtual threads for scanner and IO pools |
| HTTP | Ktor server (Netty) | `PartialContent` plugin for HTTP Range requests, which audio seeking needs |
| MCP | `io.modelcontextprotocol:kotlin-sdk` | Has a Ktor integration for Streamable HTTP |
| DB | SQLite via `org.xerial:sqlite-jdbc`, FTS5 | WAL mode. Plain JDBC plus a small repository layer. Numbered SQL migrations. |
| Images | `javax.imageio` + TwelveMonkeys (PSD, TGA, TIFF, BMP, ICO, PCX, WebP, …) | Generates thumbnails and converts formats browsers can't show |
| Aseprite | Small reader for frame 0 (documented format, zlib cels) | Milestone 4 |
| Audio metadata | `jaudiotagger` (wav, ogg, mp3, m4a, flac) | Duration, sample rate, channels |
| Waveforms / odd audio | `ffmpeg` on PATH, **optional** | Peaks, plus transcoding AIFF/WMA. Degrades gracefully if missing. |
| PDF/RTF EULAs | Apache PDFBox (text only), `javax.swing.text.rtf` | For license detection |
| Frontend | Svelte 5 + Vite + TypeScript, built by the Gradle node plugin into `resources/static` | `wavesurfer.js` for waveforms, a virtual grid |

---

## 4. Domain model

```
Root          A configured library folder, e.g. D:\GameAssets, with a layout pattern.
 └ Source     A store or origin (itch, gmd, bundles). Default license and vendor info.
    └ Collection   A pack, detected from the tree. Can nest. Carries the license.
       └ Asset     A *logical* asset: a sprite, a sound, an animation, a tileset, a font.
          └ File   A physical file: one variant (format, size, colourway) or a companion.
Tag, Like, LicenseRecord, Board (manual curated list)
```

### Asset vs File (variant grouping)

Search, likes and tags work on **Assets**. Previews and vendoring pick a **File**.

- **Variant key.** Start from the file's path relative to the collection, then:
  1. Remove the extension.
  2. Remove path segments that only describe format, size or colourway. They match a configurable list of regexes, for example
     `^(png|jpe?g|ogg|wav|mp3|m4a|svg|eps|ai|psd|vector|sprites?|sfxs?)$`,
     `^\d+\s*[xх×]\s*\d+$`, `^(pictures|faces|icons?)\s*\(?\d+\s*[xх×p]?`,
     `^(@?[1-4]x|double|default|hd|sd|retina|stereo|mono)$`,
     `^(base|normal|greyscale|grayscale|negative|shadow)$`.
     The stripped values become **variant attributes** (`format=ogg`, `size=640`, `tone=greyscale`).
  3. Normalise case and Unicode lookalikes (Cyrillic `х` → `x`).

  Files with the same key in the same collection form one asset.
  Example: `…/SFXs/wav/energy_sparks_deactivation_08.wav` and `…/SFXs/ogg/energy_sparks_deactivation_08.ogg` → one asset with two variants.
- **Sequence key.** Files named `<stem>[_-]?<digits>.<ext>` in the same directory, with three or more consecutive frames, collapse into one asset of kind `animation`, ordered by frame number. The directory name (`Idle`, `Walking`) is used as the animation name. Example: `Idle_000.png`…`Idle_029.png` → "Goblin Knight – Female / Idle" (30 frames).
  - Exception: a directory with more than 100 numbered files whose images do not share dimensions (a tile pack's `tile_0000…`) is treated as **individual tiles**, not an animation. Dimension checks happen in the metadata phase, which can split a group.
- **Companions.** Files that describe another file attach to it with role `companion`: `.atlas.txt`, `.json` with the same stem, `.tsx`, `.tmx`, `Tilesheet (*.txt)`, `.scml`, `.spine`, `.efkefc`, `.fnt`.
- **Preferred variant** (thumbnails, default vendoring): highest-resolution raster in a browser format, then PNG over JPEG; for audio, `ogg` > `wav` > `mp3` > `m4a`. Preferences can be changed per vendor profile (section 10).

Grouping is **deterministic and recomputed on rescan**, but human data (likes, tags, vendor history, board entries) is keyed to the asset's stable `asset_key`. Regrouping therefore never loses it. Users can split or merge assets manually; a manual override wins over grouping rules.

**Asset keys come from content, not paths** (`scan/AssetIdentity`). Every grouped file is hashed (SHA-256, stored in `file.sha256` and reused while size and mtime are unchanged). A new asset's key is `sha256:<hash of its preferred file>`; after that the key is opaque. On each scan a grouped asset takes the key of the known asset it shares the most files with (same path scores 2, same content scores 1), so moving or renaming a pack keeps every key. Details:

- Two places holding identical files get `sha256:<h>` and `sha256:<h>~2`, assigned in path order.
- When regrouping merges assets (a wav and an ogg that used to be separate), the survivor keeps one key and the others' human data moves to it; human-set category, description and hidden fill gaps on the survivor.
- Keys from before hashing (`<source>/<collection>::<kind>:<name>`) are renamed to content keys on the first scan after the upgrade, carrying their human data along. A file that cannot be read keeps its existing key.
- The vendor credits marker (`gab:` + hash of the key) changes once with that rename, so re-vendoring an asset vendored before the upgrade adds a new `ASSETS.md` line rather than updating the old one.

### Kinds and categories

- `kind` is detected and fixed: `image`, `animation`, `tileset`, `audio`, `font`, `vector` (svg/ai/eps), `source` (psd/aseprite/cdr), `model`, `doc`, `other`.
- `category` is a classification from a controlled vocabulary; humans or AI set it. Starting set:
  `sprite`, `character`, `enemy`, `prop`, `tile`, `tileset`, `background`, `portrait`, `icon`, `ui-panel`, `ui-button`, `ui-bar`, `ui-frame`, `fx`, `sfx`, `ui-sfx`, `music`, `ambience`, `voice`, `font`.

---

## 5. Scanning pipeline

```
Phase 1  walk        fast: path, size, mtime → file rows        (UI usable after this)
Phase 2  group       variant / sequence / companion grouping   → asset rows
Phase 3  collections detect packs, display names, license files → collection rows
Phase 4  extract     dims, frames, duration, channels, hash     (background pool)
Phase 5  media       thumbnails, waveform peaks                 (background, lazy-first)
Phase 6  index       FTS rows for changed assets
```

- **Incremental.** A file is unchanged if `(size, mtime)` match the previous scan; unchanged files skip phases 4 and 5. Each scan run has a `scan_id`. Files not seen in a run are marked `missing`, not deleted, so a disk that isn't mounted doesn't wipe your likes.
- **Move detection.** Built on SHA-256 content keys (section 4): a moved file's asset keeps its key, so its human data stays with it. Hashing runs between grouping and indexing, only for new or changed files.
- **Docs folder.** A folder named `docs` directly inside a source folder (the root when the layout has no `{source}`) is never indexed. `docs/<folder>/` is read for license files on behalf of every collection whose path contains a folder of that name, so pack EULAs, readmes and UCS sheets can sit outside the asset grid without losing license detection. License files inside the collection still win.
- **Ignore rules.** These are built in and can be extended per root through a `.assetignore` file using gitignore syntax:
  `__MACOSX/`, `.DS_Store`, `Thumbs.db`, `desktop.ini`, `*.meta`, `*.import`, `~$*`.
  Zip files are recorded as `archive` and not opened in v1.
- **Concurrency.** The walk runs on one thread (disk-bound). Extraction and media work run on a bounded pool (default: CPU count) with IO throttling, so browsing stays responsive during a cold scan. Thumbnails generate **on first request** with priority, and in a background backfill otherwise.
- **Triggers.** A scan runs at startup (incremental), from the UI or MCP (`rescan`), and optionally from a `WatchService` file watcher (milestone 4).
- Scan progress and errors are stored in `scan_run` and shown in the UI. Unreadable files are reported, not fatal.

### Collection detection

Each root has a **layout pattern**; the default is:

```toml
[[roots]]
path    = 'D:\GameAssets'
layout  = '{source}/{category}/{collection}/**'
# 2d/tilesets/pixel-platformer fits the same pattern (category = tilesets)
```

Further rules:

1. A directory containing a **license marker** file (section 6) is a collection root even below the pattern depth. Nested collections are allowed; an asset belongs to its nearest collection.
2. A directory can contain a `.assetpack.toml` override (display name, license, author, URL, "not a collection").
3. **Display name**: the override if set; otherwise, if the collection directory has exactly one real subdirectory (ignoring junk), use that subdirectory's name (`RPG Monsters Vol 2`); otherwise title-case the folder name, splitting on `_`, `-` and camelCase.
4. `{category}` becomes the tag `category:<value>` (origin `path`) on every asset in the collection.

---

## 6. License inference

Every asset has one **effective license**: its collection's. Each collection keeps every license *claim* as a `license_record` with an origin, and the most trusted one wins:

| Winning claim | Collection status | Meaning |
|---|---|---|
| `human` | `confirmed` | A person set or confirmed it |
| `detected`, standard license with confidence ≥ 0.8 | `detected` | Matched a known license in a license file |
| `detected`, custom or low confidence | `review` | A license file exists but needs reading |
| `ai` | `suggested` | An agent suggested it via MCP |
| `store` (source default from config) | `default` | e.g. the GameDev Market Pro Licence |
| none | `unknown` | |

The winner is materialised in `collection.license_record_id` / `license_status`, so search can filter and badge without extra work. Detection reruns on every scan; `human` and `ai` records are never touched by a scan. (Per-asset overrides and parent-collection inheritance are not built; packs almost always carry one license.)

**Detection** runs per collection after indexing (`LicenseDetector`, `LicenseService.refreshAll`):

1. Find candidate files up to three levels below the collection folder: names containing `licen[cs]e` or `eula`, or starting with `copying|copyright|terms|credits|attribution` (ranked first), and `readme` files (ranked last). Extensions: txt, md, rtf, pdf, html. Text is extracted with PDFBox (first 10 pages) or Swing's RTF kit; plain text is read as UTF-8 with a Windows-1252 fallback; capped at 256 KB. A **readme only counts** if it contains real license wording (`commercial`, `redistribut`, `EULA`, `license:`, "you may not use", …), so "please install this free font" readmes are skipped.
2. Match ordered rules, each mapping to an SPDX id or `LicenseRef-*`, with a confidence score:

   | Pattern (case-insensitive) | Result |
   |---|---|
   | `CC0`, `creative commons zero`, `publicdomain/zero` | `CC0-1.0` (high) |
   | `creative commons attribution[- ]share`, `by-sa/(\d\.\d)` | `CC-BY-SA-x` |
   | `non-?commercial`, `by-nc` | `CC-BY-NC-x`, with commercial use off |
   | `creative commons attribution`, `/by/(\d\.\d)` | `CC-BY-x` |
   | `SIL Open Font License` | `OFL-1.1` |
   | `MIT License`, `Apache License` … | as SPDX |
   | anything else that looks like license text | `LicenseRef-custom` (low; needs review) |

3. Independently of the license id, extract **permission flags** with phrase rules: `commercial_ok`, `attribution_required` (plus a "Credits: Name" line when there is one), `no_redistribution` ("redistribute", "resell", "share … as is"), `no_extraction` (end users must not be able to pull the asset out of the product), `no_logo_use`, `no_nft`, `modification_ok`. For known licenses the catalog's flags win and text only fills gaps; "crediting … is not a requirement" sets attribution to false.
4. Store a `license_record`: spdx, name, flags, source file, ~700-character excerpt, confidence, origin, rationale, actor and timestamp. An unchanged detection keeps its row.

In practice: a pack with a CC0 `License.txt` → CC0 (detected); a vendor's own EULA → review; packs from a store with one licence for everything → store default; packs with no license information and no source default → unknown.

**Source defaults** are set once by a human, for stores whose packs share one licence and rarely ship a license file:

```toml
[sources.gmd]     name = "GameDev Market"  default_license = "LicenseRef-GameDevMarket-Pro"
[sources.bundles] name = "Bundles"         # varies per pack; no default
```

**Known store licenses** are built in, so a source default carries its flags without needing a license file:

| Id | Store | Flags |
|---|---|---|
| `LicenseRef-GameDevMarket-Pro` | [GameDev Market Pro Licence](https://www.gamedevmarket.net/terms-conditions/#pro-licence). GameDev Market has a single licence for every asset. | `commercial_ok`, `modification_ok`, unlimited projects; `no_redistribution` (outside the Media Product), `no_extraction`, `no_logo_use`, `no_nft` |

The UI shows a coloured license dot on every card and collection, and a badge in the detail panel and collection header:

- **green**: usable in a commercial game without credit (CC0, GDM Pro, OFL);
- **blue**: credit required (CC-BY, MIT);
- **amber**: custom terms, or a license file still under review;
- **red**: unknown or non-commercial.

No-redistribution, no-extraction, no-logo and no-NFT clauses don't change the colour (they are standard for paid store licenses and don't stop you shipping a game). They are listed as **warnings** in the license panel, in vendor snippets (as comments) and in MCP results.

The **Licenses** review queue lists collections with status `review`, `suggested` or `unknown`. From the queue a person can **Confirm** the current claim (copied to a `human` record), **Change…** it (catalog license or custom name, credit line, three-state flags), **Revert to automatic** (drop the human record), or **View text** of the license file. AI can *suggest* a license (after reading the file through MCP) but cannot confirm one.

---

## 7. Tagging and classification

- Tags are short lowercase slugs: input is normalised (`"Sci Fi"` → `sci-fi`, max 40 characters). Namespaced tags (`style:…`) are not built.
- **Category** is separate from tags: one value per asset from a controlled vocabulary (`Categories.all`: character, enemy, npc, portrait, prop, item, weapon, vehicle, tile, tileset, background, environment, icon, ui-panel, ui-button, ui-bar, ui-frame, ui-element, cursor, fx, particle, sfx, ui-sfx, music, ambience, voice, font, other). Unknown categories are rejected.
- Every tag assignment records its **origin**: `path`, `human`, or `ai` (with confidence and actor). In the UI, human tags are solid, AI tags dashed purple with ✓/× buttons, and path tags muted. Category and description record their origin too.
- **Human beats AI.** Removing an AI or path tag stores a human *rejection*, so neither a rescan nor re-classification brings it back (the detail panel lists removed tags with a "restore" link). AI never overwrites a category or description a human set.
- **Review.** A classification sets `ai_pending`. *Accept* promotes the AI tags, category and description to `human`; *reject* turns the AI tags into rejections and clears AI-set fields. Both work per asset (detail panel) or in bulk (basket). Individual AI tags can be kept (✓) or removed (×).
- **Path tags** come from the layout's `{category}` folder only (`2d`, `audio`, `gui`, `kits`, …), regenerated each scan. Splitting deeper folder names into tags was dropped: those words are already searchable through the `path_tokens` FTS column.
- **Description.** Each asset has an optional free-text description (for example "Blue rounded UI button, idle state, flat style"). It is indexed for full-text search, and it is the biggest improvement for opaque filenames like `393.png`. AI agents are the main authors; people can edit it.
- **Bulk operations:** add or remove tags, and accept or reject AI suggestions, for everything in the basket.
- **Tag vocabulary.** `list_tags` returns the category vocabulary and the tags in use with counts, so AI agents reuse existing tags instead of inventing synonyms. Renaming, merging and aliasing tags is not built yet.
- The effective tags are materialised as `asset.tags_text` (`"a,b,c"`) after every edit, feeding the FTS `tags` column (incremental reindex) and the `tag:` filter.

**AI classification loop (MCP):**

```
next_unclassified(collection_id?, kind?, limit=24)       # ordered by collection, then folder
  → preview_assets(ids)                                   # one labelled grid image for the whole batch
  → classify_assets([{asset_id, category, tags[], description, confidence}])
```

Previews (`PreviewRenderer`) are kept small to save context:

- **images**: up to 512 px on a checkerboard; tiny pixel art is enlarged with nearest-neighbour;
- **animations**: a contact sheet of up to 12 evenly spaced frames;
- **audio**: a waveform PNG (WAV/AIFF decoded with javax.sound; OGG/MP3 through `ffmpeg` when it is on PATH, otherwise no image) plus the duration in the caption;
- **fonts**: a TTF/OTF specimen.

SVG and EPS/AI vectors have no preview yet.

---

## 8. Search and ranking

**Index.** There is one FTS5 table per *asset*, using the `porter unicode61 remove_diacritics 2` tokenizer. Columns and their weights:

| Column | Content | BM25 weight |
|---|---|---|
| `name` | display name, split on `_ - . space camelCase digits` | 10 |
| `tags_human_ai` | human and AI tags | 6 |
| `description` | free text | 4 |
| `collection` | collection display name, source name | 2 |
| `path_tokens` | path tags and remaining path tokens | 1.5 |

**Query language** (parsed server-side, used by both the UI and MCP):

```
blue button kind:image category:ui-button tag:pixel-art -tag:greyscale
collection:"Forest Tiles" source:itch license:cc0 license:commercial
ext:ogg w>=64 h<=128 dur<2s frames>1 is:liked is:vendored is:unclassified
```

| Filter | Values |
|---|---|
| `kind:` | image, animation, audio, font, vector, source, model, doc, archive, other, all (comma-separated) |
| `tag:` / `-tag:` | effective tags (normalised like tag input) |
| `category:` / `cat:` | a vocabulary value, or `none` |
| `license:` / `lic:` | `unknown`, `review` (review + suggested), `confirmed`, `detected`, `default`, `suggested`, `commercial`, `noncommercial`, `attribution`, `free` (commercial and no credit needed), `custom`; anything else matches the SPDX id (`license:cc0`) |
| `is:` | `liked`, `vendored`, `hidden`, `unclassified`, `classified`, `ai-pending`, `untagged` |
| `source:`, `collection:`, `ext:` | substring or exact match |
| `w`, `h`, `dur`, `frames` | `<`, `<=`, `>`, `>=`, `=`; durations in `s` or `ms` |

- Free-text terms are combined with AND, and the last term gets prefix matching (`butt*`) for type-ahead. A small synonym table expands terms: `sfx↔sound`, `bg↔background`, `btn↔button`, `ui↔gui↔hud`, `explosion↔blast`.
- Only `tag:` can be negated; `-word` excludes a free-text term.
- **Facets.** The first page of every search also returns counts over the whole filtered set for kind, category, license (SPDX), the top 20 tags and the top 12 collections. The UI shows category, tag and license facets as chips under the result count; clicking one appends that filter to the query.

**Ranking.** Likes multiply text relevance. They do not add to it, for two reasons:

- A liked asset still has to **match** the query; likes never pull in unrelated results.
- BM25 scores vary by query, so a multiplier is scale-independent where an additive bonus is not.

```
score = relevance × asset_boost × collection_boost × freshness

relevance        = -bm25(asset_fts, 10, 6, 4, 2, 1.5)
asset_boost      = 1 + 0.5 · ln(1 + likes) + 0.25 · ln(1 + times_vendored)
collection_boost = 1 + 0.1 · ln(1 + total likes on assets in the collection)
freshness        = 1.0   (reserved; see "like decay" below)
```

| Likes | 0 | 1 | 3 | 5 | 10 | 20 | 50 |
|---|---|---|---|---|---|---|---|
| asset_boost | 1.00 | 1.35 | 1.69 | 1.90 | 2.20 | 2.52 | 2.97 |

- More likes always rank higher, with diminishing returns, so one heavily liked asset can't take over every result page.
- `times_vendored` is an implicit signal. You vendored it, so you probably liked it.
- The boosts are **precomputed columns** (`asset.boost`, `collection.boost`), updated whenever a like is added. SQLite then needs no math functions, and the ORDER BY stays a cheap multiplication.
- With an empty query, results are sorted by `asset_boost DESC, recently_liked DESC, name`. Other sort options: name, newest, size, duration.
- **Hidden.** A human can hide an asset ("never show me this"). Hidden assets are excluded unless the query includes `is:hidden`.
- Later: **like decay** (half-life on like timestamps, so recent taste counts more) and **contextual likes** (a like given while the query was "explosion" boosts that asset more for similar queries). The `like_event` table already stores timestamp and query, so both can be added without a migration.

**Like semantics.** Clicking ♥ adds one like, and repeated clicks add more (strength of preference). Shift-click or a long press removes one. Likes are recorded as events with timestamp, actor and the active query. By default **only human likes count toward ranking**; the MCP interface can read likes but not add them (configurable via `mcp.allow_likes`), so the ranking keeps reflecting your taste.

---

## 9. UI

A single-page app served at `http://127.0.0.1:7420/`.

```
┌───────────────────────────────────────────────────────────────────────────────┐
│ [🔍 blue button kind:image________________]  [Images][Audio][Anim][Fonts][All] │
├──────────────┬───────────────────────────────────────────────┬────────────────┤
│ SOURCES      │ ┌────┐┌────┐┌────┐┌────┐┌────┐┌────┐          │  PREVIEW       │
│ ▾ itch       │ │ ▦  ││ ▦  ││ ▦  ││ ▶~~││ ▶~~││ ▦  │  grid    │  [  image  ]   │
│   ▸ audio    │ └────┘└────┘└────┘└────┘└────┘└────┘ virtual  │  zoom 1x 2x 4x │
│   ▸ gui      │  ♥3   CC0  ⚠    ♥1                   scroll   │  bg ▢ ▣ ■ ⬚    │
│ ▸ bundles    │ ┌────┐┌────┐┌────┐ …                          │  ▶ play / loop │
│ ▸ 2d         │                                               │ Name, pack     │
│ FACETS       │                                               │ License [CC0]  │
│ Kind  ▢ ▢    │                                               │ Tags 👤🤖📁 +   │
│ License ▢ ▢  │                                               │ Variants ▾     │
│ Tags  ▢ ▢    │                                               │ [♥ Like 3]     │
│              │                                               │ [⧉ Vendor]     │
├──────────────┴───────────────────────────────────────────────┴────────────────┤
│ Basket: 4 assets  [Vendor all] [Tag…] [Add to board…]   Scan: idle · 12,480    │
└───────────────────────────────────────────────────────────────────────────────┘
```

**Previews**

- **Images.** Checkerboard background for transparency, with a background colour toggle (light, dark, magenta, custom). Small images (≤ 64 px, typical pixel art) use `image-rendering: pixelated` and integer zoom. Hovering shows dimensions and pixel coordinates.
- **Animations.** Flipbook player with an fps slider (default 12; uses fps from Spine or Aseprite companion data when present), play/pause, frame scrubber and onion skin (later).
- **Tilesets.** Grid overlay using the tile size from the companion `.txt` or `.tsx`, or a guessed one; click a tile to copy its index.
- **Audio.** Cards in the grid show duration and a mini waveform. **Hover plays** the sound (debounced, one at a time, like sample-library browsers); Space plays or stops the focused card. The detail panel shows a full wavesurfer waveform with seek, loop and volume, plus metadata (sample rate, channels, peak dB). It uses HTTP Range requests for seeking.
- **Fonts.** Specimen rendered through `@font-face` from the asset URL, with editable sample text.
- **Variants.** A dropdown in the detail panel switches the preview between formats, sizes and colourways.
- **Server-converted formats.** PSD (composite), TGA, TIFF, DDS (best-effort) and Aseprite (frame 0) are converted to PNG and cached. Formats that can't be previewed (AI, EPS, CDR, Spine) show a type icon plus "open in Explorer".

**Interaction**

- Keyboard: arrow keys move, Enter opens the detail panel, Space plays, `L` likes, `V` vendors, `T` focuses the tag box, `B` adds to the basket, `H` hides.
- Multi-select feeds the **basket**, which supports bulk vendoring, tagging and adding to a board. Shift+click and Shift+arrow keys select a range, Explorer-style: a plain click or arrow move sets the anchor, and the range from the anchor to the current asset (in result order) is in the basket. Moving back towards the anchor shrinks the range, but only removes assets that range added, so assets basketed earlier (from other searches or with Ctrl-click) stay. A new search resets the anchor. Ctrl-click or `B` toggles one asset.
- **Boards** are manual collections (such as "Project Raiders — candidates"). They're listed in the sidebar; opening one shows its assets in the order they were added (search, filters and sorts still apply, and hidden and non-media assets are included). The board header renames, deletes, and vendors the whole board as one snippet. Assets are added from the detail panel or the basket bar ("Add to board…", which can also create a board), and taken off with `Delete`, the basket's "Remove from board", or the × on a board chip in the detail panel. `board:<name>` searches across boards.
- Review queues: unclassified assets, AI suggestions waiting for confirmation, licenses needing review.
- "Open in Explorer" (`explorer /select,"<path>"`) and "Copy path".

---

## 10. Vendoring

The **Vendor** button copies a PowerShell snippet to the clipboard. You paste it into a terminal whose current directory is the game project. The snippet copies the chosen variant (and its companions), copies the collection's license file, and appends a line to a credits manifest.

**No engine assumptions.** By default, files are copied into the directory the snippet is run from. Options in the UI (remembered per browser):

- **Destination folder.** A relative path such as `art/ui`; empty means the current directory.
- **Keep pack structure.** Writes to `<dest>/<collection-slug>/<file>` instead of `<dest>/<file>`.
- **Variant.** Defaults to the preferred variant. Audio order is ogg > wav > mp3 > m4a; images use the largest PNG.
- **Credits manifest.** On by default; appends to `<dest>/ASSETS.md`.

**Generated snippet** (example):

```powershell
# Game Asset Browser: Battle Theme | Fantasy Music Pack | bundles
$ErrorActionPreference = 'Stop'
$dest = Join-Path (Get-Location) '.'
New-Item -ItemType Directory -Force -Path $dest | Out-Null
Copy-Item -LiteralPath 'D:\GameAssets\bundles\audio\fantasymusicpack\OGG\Battle_Theme.ogg' -Destination $dest
$m = Join-Path $dest 'ASSETS.md'
$line = '- Battle_Theme.ogg | Fantasy Music Pack (bundles) | gab:8f3c21'
if (-not ((Test-Path -LiteralPath $m) -and (Select-String -LiteralPath $m -SimpleMatch 'gab:8f3c21' -Quiet))) { Add-Content -LiteralPath $m -Encoding UTF8 -Value $line }
Write-Host 'Vendored 1 file(s) ->' $dest
```

Snippet generation rules:

- Paths use **single-quoted** strings with `'` doubled, and `-LiteralPath` everywhere, because names like `[1]` and `Х` are common.
- Snippets must run correctly in **Windows PowerShell 5.1**. When a path contains non-ASCII characters, the generator switches to a double-quoted string with `$([char]0x0425)` escapes (and escapes `` ` `` and `$`), so pasting into a non-UTF-8 console can't corrupt the path.
- The snippet is **idempotent**: the manifest marker (`gab:<asset-key-hash>`) prevents duplicate lines, and `Copy-Item` overwrites the file.
- Multi-asset (basket or board) vendoring emits one snippet with an array of `@(src, dest)` pairs and a loop.
- Animations copy every frame of the chosen variant into a folder named after the asset (`giant-goblin-female-idle/`), so two characters' `Idle` animations never collide.
- License warnings appear in the snippet header and in the UI before copying: `no_redistribution`, `attribution_required` (the manifest line includes the attribution text), `non-commercial`, `unknown`.
- Clicking Vendor increments `times_vendored`, an implicit ranking signal.

The MCP `vendor_assets` tool performs the same copy **directly** into a `project_dir` the agent supplies, so no snippet is needed. It returns the list of files written and any license warnings.

---

## 11. MCP interface

Built on the MCP Kotlin SDK (`mcp/AssetMcp.kt`). Two transports share the same tools:

- **Streamable HTTP** at `http://127.0.0.1:<port>/mcp`, mounted in the same Ktor server as the UI (the SDK's `McpJson` is the app-wide JSON config). It has the SDK's DNS-rebinding protection plus our Host/Origin guard.
- **stdio** via `asset-browser mcp`, for clients that launch servers themselves. It opens the same database, doesn't scan, and omits `rescan`. stdout carries only JSON-RPC: `System.out` is redirected to stderr, as is logging.

The server sends usage **instructions** (a sketch of the query language and the typical flows) on initialize. The full query-language reference is too long for the instructions, which some clients truncate, so the `query_help` tool returns it (`search/QueryLanguage.kt`). `QueryLanguageTest` fails if a filter key, kind, `is:` flag or `license:` keyword is missing from it. The tools are thin wrappers over the service layer. Previews come back as MCP image content. Tool errors are returned as `isError` results with a readable message.

**Results are compact plain text, not JSON** (`mcp/McpFormat.kt`). In the first version, a JSON listing repeated every key, plus the collection name and license, on every asset, so the text cost about ten times as much context as the preview image beside it. Now:

- listings have one line per asset (`7938 | KickPunch01 | audio wav 0.15s | c13 | audio`), with each collection and its license listed once as `c<id>`;
- `next_unclassified` groups assets under collection and folder headings;
- defaults (no likes, no category, a single frame) are left out;
- `get_asset` collapses animation frames to one line per variant;
- `preview_assets` doesn't repeat file paths (`get_asset` has them).

On a real library this made the common calls 50–75% smaller (a 29-result search went from about 8.5k to 2.6k characters). `vendor_assets` still returns JSON, since it's called rarely and its file list is the point.

| Tool | Purpose |
|---|---|
| `search_assets(query, kinds?, collection_id?, sort?, limit≤50, offset)` | Same query language and ranking as the UI. Returns id, name, kind, collection, license and status, category, tags, likes, dims/duration/frames, variant count. |
| `query_help()` | The full query-language reference: free text, every filter and its values, how comma-separated values combine, numeric filters, sorts, examples. |
| `get_asset(asset_id, include_preview=true)` | Full detail (files capped at 40, tags with origin, rejected tags, license record with flags and warnings) plus a preview image. |
| `preview_assets(asset_ids≤24)` | One labelled grid image (`#id name` under each tile) for comparing or classifying a batch. |
| `list_collections(filter?, source?, limit)` / `get_collection(collection_id)` | Collections with effective license and status; `get_collection` adds every license claim considered. |
| `read_license(collection_id)` | Full text of the detected license file (capped at 20k characters). |
| `list_tags(prefix?)` | Category vocabulary, top tags with counts, known license ids. |
| `next_unclassified(collection_id?, kind?, limit≤50)` | The classification work queue. |
| `classify_assets(items[])` | Category, tags and description as AI suggestions (up to 200 items). Reports fields kept because a human set them. |
| `suggest_license(collection_id, spdx, rationale, …)` | Records an AI license suggestion; says whether a higher-priority claim still wins. |
| `vendor_assets(asset_ids, project_dir, dest?, keep_structure?, manifest?, variants?)` | Copies files into an existing absolute `project_dir` and appends to `ASSETS.md` there. Refuses a `dest` outside `project_dir` and any `project_dir` inside a library root. Returns files written and license warnings; counts as a vendor event. |
| `get_vendor_snippet(asset_ids, dest?, keep_structure?, manifest?)` | The PowerShell snippet instead (doesn't count as vendored). Both vendor tools take `board` instead of `asset_ids` to vendor a whole board. |
| `list_boards()` / `get_board(board, query?, limit≤200, offset)` | Boards with counts; one board's assets in board order (search rows plus item notes). `board` is an id or exact name. |
| `create_board(name, description?, asset_ids?, note?)` / `add_to_board(board, asset_ids, note?)` / `remove_from_board(board, asset_ids)` | Curate boards. Items and boards record `added_by` / `created_by = ai`. |
| `update_board(board, name?, description?)` / `delete_board(board)` | Rename or delete; the descriptions tell the agent to do this only when the user asks. |
| `scan_status()` / `rescan()` | Scan progress and counts; start an incremental rescan (HTTP only). |

Prompt: `classify_collection(collection_id)` walks the agent through list_tags → next_unclassified → preview_assets → classify_assets until the collection is done.

Not built: MCP resources (`asset://…`). The MCP interface **cannot** like, hide, delete or confirm licenses. Those stay human signals.

**Connecting Claude Code** (server running):

```
claude mcp add --transport http assets http://127.0.0.1:7420/mcp
```

or, stdio (no UI server needed):

```
claude mcp add assets -- C:\path\to\game-asset-browser\bin\game-asset-browser.bat mcp
```

---

## 12. REST API (for the UI)

As built (milestones 1–3):

```
GET   /api/status                         scan status, counts by kind, review counts {aiPending, unclassified, licenses}
POST  /api/scan                           start a rescan (409 if running)
GET   /api/sources                        sources → collections (name, license, status, level)
GET   /api/search?q=&kinds=&collection=&sort=&limit=&offset=&facets=1
GET   /api/assets/{id}                    detail: files, tags (+origin), rejectedTags, license record, origins, aiPending
PATCH /api/assets/{id}                    {category?, description?, hidden?}   (null clears)
POST  /api/assets/{id}/tags               {add:[], remove:[]}
POST  /api/assets/{id}/review             {accept: bool}
POST  /api/assets/{id}/likes              {delta: +1|-1, query?}
GET   /api/assets/{id}/thumb?size=
POST  /api/bulk/tags                      {ids, add, remove}
POST  /api/bulk/update                    {ids, category?, hidden?}
POST  /api/bulk/review                    {ids, accept}
GET   /api/tags?prefix=&limit=            GET /api/categories
GET   /api/collections/{id}               PATCH /api/collections/{id} {name}   (blank name resets)
GET   /api/collections/{id}/license       effective + all claims
PUT   /api/collections/{id}/license       {spdx, name?, url?, flags?, attributionText?}   (human)
DELETE /api/collections/{id}/license      drop the human decision
POST  /api/collections/{id}/license/confirm
GET   /api/collections/{id}/license/text  text/plain
GET   /api/licenses/catalog               GET /api/review/licenses
GET   /api/files/{id}/raw | /thumb | /preview      POST /api/files/{id}/reveal
POST  /api/vendor/snippet                 {assetIds, variants, dest, keepStructure, manifest, record} → {script, warnings}
```

Not built yet: SSE scan progress (the UI polls `/api/status`), per-source license editing (use `config.toml`).

---

## 13. Storage, schema and config

**Locations:**

- Config: `%APPDATA%\GameAssetBrowser\config.toml`.
- Data: `%LOCALAPPDATA%\GameAssetBrowser\` containing `assets.db`, `thumbs/<hash[0:2]>/<hash>-256.png`, `previews/` and `peaks/`.
- Thumbnail size budget: about 15k assets × about 20 KB ≈ 300 MB, which is acceptable.

**Human data is the only irreplaceable data.** It lives in its own tables (`like_event`, `tag_assignment` where origin is human, `override`, `board`, license confirmations). It is exported on a schedule to `human-data.jsonl` next to the DB, and can be re-imported by `asset_key`. Everything else can be rebuilt by a rescan.

**Schema (abridged):**

```sql
CREATE TABLE source      (id INTEGER PK, root_id, key TEXT UNIQUE, name, default_license_id, vendor_url);
CREATE TABLE collection  (id INTEGER PK, source_id, parent_id, rel_path TEXT, name, name_override,
                          license_record_id, likes INT DEFAULT 0, boost REAL DEFAULT 1, UNIQUE(source_id, rel_path));
CREATE TABLE asset       (id INTEGER PK, asset_key TEXT UNIQUE, collection_id, kind, category,
                          name, description, preferred_file_id, frame_count, width, height, duration_ms,
                          likes INT DEFAULT 0, times_vendored INT DEFAULT 0, boost REAL DEFAULT 1,
                          hidden INT DEFAULT 0, classified_at, first_seen_scan, missing INT DEFAULT 0);
CREATE TABLE file        (id INTEGER PK, asset_id, rel_path TEXT, ext, role TEXT /*variant|frame|companion|source*/,
                          variant_attrs JSON, frame_index INT, size INT, mtime INT, sha256,
                          width, height, duration_ms, sample_rate, channels, last_seen_scan, missing INT);
CREATE TABLE tag         (id INTEGER PK, name TEXT UNIQUE, namespace, alias_of);
CREATE TABLE tag_assignment (asset_id, tag_id, origin TEXT /*path|human|ai*/, rejected INT DEFAULT 0,
                          confidence REAL, actor TEXT, created_at, PRIMARY KEY(asset_id, tag_id, origin));
CREATE TABLE like_event  (id INTEGER PK, asset_id, delta INT, actor TEXT, query TEXT, created_at);
CREATE TABLE license_record (id INTEGER PK, spdx TEXT, commercial_ok, attribution_required, attribution_text,
                          no_redistribution, modification_ok, source_file, excerpt, confidence,
                          origin TEXT /*detected|human|ai*/, confirmed_at);
CREATE TABLE board(id, name UNIQUE NOCASE, description, created_by, created_at, updated_at);
CREATE TABLE board_item(board_id, asset_key, position, note, added_by, added_at);  -- keyed by asset_key, like other human data
CREATE TABLE override    (asset_key, kind TEXT /*split|merge|license|name*/, payload JSON);
CREATE TABLE scan_run    (id, root_id, started_at, finished_at, files_seen, added, changed, missing, errors JSON);
CREATE VIRTUAL TABLE asset_fts USING fts5(name, tags, description, collection, path_tokens,
                          content='', tokenize='porter unicode61 remove_diacritics 2');
```

---

## 14. Security and safety

- Binds to `127.0.0.1` only. The `/mcp` and `/api` endpoints check the `Origin` and `Host` headers to block DNS rebinding.
- Files are served **only by asset or file id**, never by a raw path, so path traversal is impossible.
- SVG is served with `Content-Security-Policy: script-src 'none'` and displayed through `<img>`.
- The library is never written to. `vendor_assets` writes only inside the `project_dir` it is given, and refuses paths that resolve outside it.
- Long scans and media work are bounded and cancellable. A malformed file fails only its own row.

---

## 15. Code layout

```
src/main/kotlin/io/github/edwiny/assetbrowser/
  Main.kt                 CLI: init | serve | scan | mcp (stdio)
  config/                 AppConfig: TOML config, roots, layouts, sources (default licenses)
  db/                     Database: connection pool, single writer, migrations (resources/db/V001…, V002…)
  scan/                   Walker (ignore rules), Grouper (variant/sequence/companion), Kinds, Metadata, Scanner (phases)
  license/                License (flags, levels, catalog), LicenseDetector (txt/md/rtf/pdf/html), LicenseService (claims, precedence, review)
  media/                  Thumbnailer (TwelveMonkeys readers), PreviewRenderer (MCP previews: image, contact sheet, waveform, specimen, grid)
  search/                 Query (parser, synonyms), FtsIndexer, SearchService (FTS + ranking + facets)
  service/                AssetService (detail, likes, collections), Ranking, TagService (tags, categories, classify, review), VendorService
  web/                    Server: Ktor module, REST routes, static UI, /mcp mount
  mcp/                    AssetMcp: tools, instructions and the classify_collection prompt (thin wrappers over service/)
ui/                       Svelte 5 app (Vite) → built into the jar's static/ resources
```

Rule: `web/` and `mcp/` contain no business logic. Both call `service/`, so the UI and agents always behave the same way.

---

## 16. Milestones

1. **Index and browse** *(done)*. Config and roots; walk plus ignore rules; variant and sequence grouping; SQLite schema; FTS search; REST API; UI grid with image and audio preview (browser-native formats); likes and ranking; vendor snippet. *Done when you can find a sound in the library, hear it on hover, like it, and vendor it.*
2. **Collections and licenses** *(done)*. Layout-pattern collection detection, display-name overrides (rename), license detection (txt, md, rtf, pdf, html), source defaults, license badges and the review queue, facets, the full query language.
3. **Tags and MCP** *(done)*. Path tags, human tagging and bulk tagging, the MCP server over HTTP and stdio (search, get with preview images, preview grid, classify, queue, licenses, vendor), AI suggestion review, the `classify_collection` prompt.
4. **Richer media.** PSD, TGA and Aseprite conversion, animation player and contact sheets, tileset grid, waveforms via ffmpeg, fonts, file watcher, human-data export and import, boards *(boards done)*.
5. **Later.** Zip archives as virtual folders, 3D preview (`<model-viewer>` for glTF), duplicate detection across packs (content hash), semantic search with local CLIP-style embeddings (text → image), like decay and contextual likes.

---

## 17. Decisions and open questions

Decided (2026-11-15):

1. **GameDev Market license.** Every GameDev Market asset uses the single **Pro Licence**, built in as `LicenseRef-GameDevMarket-Pro` with the flags in section 6, for use as a source default. Its collections show status `default` (green badge); "Confirm" in the license panel upgrades one to `confirmed`. It is not "all rights": commercial use and modification are allowed in unlimited projects, but the asset may not be redistributed outside the product, extracted by players, used in a logo, or used for NFTs.
2. **No engine assumptions.** Projects may use custom engines. Vendoring copies into the **current directory** by default. The UI has an optional relative destination folder (remembered in the browser) and an option to keep the pack's folder structure. There are no engine-specific templates.
3. **Game repos are private.** `no_redistribution` is shown as an informational warning, not a blocking one, and doesn't change the badge colour. No `.gitignore` entries are generated.
4. **Licenses live on collections.** Asset-level license overrides were left out of milestone 2. Packs almost always have a single license, so per-collection claims (with a human/detected/AI/store precedence) are enough.

Still open:

5. **AI likes.** Should likes stay human-only for ranking? This is the current default.
6. **Frontend stack.** Svelte 5 + Vite, used since milestone 1.
7. **Packs with no license information.** Collections with no license file and no source default show as unknown (red). A `default_license` for their source, or a per-collection decision in the UI, clears them.
8. **Tag housekeeping.** Renaming, merging and aliasing tags is deferred until real AI-classified data shows which synonyms appear.
