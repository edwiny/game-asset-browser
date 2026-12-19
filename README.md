# Game Asset Browser

A local tool to scan, search, preview, like and vendor game assets (art, UI, sounds) from asset bundles on disk.
Design: [docs/DESIGN.md](docs/DESIGN.md).

## Quick start

Requires JDK 21 and Node.js 20+ (used to build the web UI).

```powershell
.\gradlew run --args="init D:\GameAssets"   # writes %APPDATA%\GameAssetBrowser\config.toml
.\gradlew run --args="serve"                 # scans, then serves http://127.0.0.1:7420
```

The first scan of a large library takes a few minutes. Search works as soon as indexing finishes, and
dimensions/durations fill in afterwards. Later scans only look at changed files.

Edit `config.toml` to add more roots, change the folder layout, or name sources:

```toml
[[roots]]
path = 'D:\GameAssets'
layout = '{source}/{category}/{collection}/**'

[sources.gmd]
name = "GameDev Market"
default_license = "LicenseRef-GameDevMarket-Pro"   # GameDev Market's single Pro Licence
```

Set `GAB_HOME` to keep config and data in one folder (handy for development).

Assets are identified by file content (SHA-256), so you can move or rename packs on disk and keep their
likes, tags and board entries: the next scan finds them by content.

Pack documentation you don't want in the asset grid (EULAs, readmes, sound lists) can go in a `docs`
folder directly inside the source folder, one subfolder per pack, for example
`D:\GameAssets\itch\docs\Sci-Fi Weapons Vol 1\`. It is not indexed, but license files
in it still apply to every collection with that folder name in its path.

## Using it

- **Search**: free text plus filters such as `kind:audio`, `ext:ogg`, `dur<2s`, `w>=64`, `is:liked`, `collection:forest`, `-exclude`, `"exact phrase"`.
  - Tags and categories: `tag:pixel-art`, `-tag:greyscale`, `category:sfx`, `is:untagged`, `is:unclassified`, `is:ai-pending`.
  - Licenses: `license:cc0`, `license:commercial`, `license:free` (commercial, no credit needed), `license:attribution`, `license:unknown`, `license:review`.
  - Facet chips under the result count (categories, tags, licenses) add a filter when clicked.
- **Like** (♥ or `L`): each like ranks the asset higher for matching searches (diminishing returns). Shift-click or `Shift+L` removes one.
- **Vendor** (`V`): copies a PowerShell snippet. Paste it in your game project's folder to copy the asset (all frames for animations), plus an `ASSETS.md` credits line with the license. Choose a destination folder and whether to keep a pack subfolder. License warnings (credit required, no redistribution, unreviewed terms) show before you copy.
- **Keys**: arrow keys move, `Space` plays/pauses, `/` focuses search.
- **Basket** (vendor, tag or board several at once): `Shift`+click or `Shift`+arrow keys select a range, like in Explorer: everything from the last asset you clicked or moved to without Shift, up to the current one, goes into the basket. Moving back shrinks the range, but never takes out assets that were in the basket before. `B` or Ctrl-click toggles a single asset in or out.

### Boards

Boards are named lists you curate, such as "Raiders - candidates". They're saved, unlike the basket, and survive rescans.

- **Create** one with **+** next to **Boards** in the sidebar, or choose **＋ New board…** in any "Add to board" picker.
- **Add** an asset with **Add to board…** under **Boards** in the asset panel, or basket several and use **Add to board…** in the basket bar.
- **Open** a board from the sidebar to see its assets in the order you added them. Search, kind filters and sorts still work inside it, and it also shows hidden assets and docs.
- On an open board: **Delete** (or **Remove from board** in the basket bar) takes assets off it, ✎ renames it, **Copy vendor snippet** vendors the whole board, and **Delete board** removes the list (the assets stay in the library).
- Search any board with `board:raiders`. The asset panel lists the boards an asset is on; click one to open it, or × to take the asset off.

### Licenses

Each collection gets a license from, in order: your decision, a license file found in the pack (`LICENSE`, `EULA`, `readme` with licence wording; txt/md/rtf/pdf/html), an AI suggestion, or the source's `default_license`. The coloured dot shows how safe it is: green (fine to ship), blue (credit required), amber (custom terms or needs review), red (unknown or non-commercial).

- Click the badge on an asset or collection to see the terms, read the license file, **Confirm** the current license, or **Change** it.
- **Review → Licenses** in the sidebar lists collections whose license is unknown, custom or only suggested.
- Collections can be renamed from their header (the folder name is kept; **Reset** restores it).

### Tags and classification

- In the asset panel, set a **category**, add or remove **tags**, and write a **description** (all searchable). Removing a suggested tag remembers that, so it isn't suggested again.
- Folder categories (`audio`, `2d`, `gui`, …) become tags automatically.
- Audio gets a rule-based category and tags from its file, folder and pack names (`sfx`, `voice`, `music`, `impact`, `hurt`, …) on each scan. A pack name only gives tags that fit a whole pack (`music`, `ambience`, `vox`), so a door creak in a gun pack isn't tagged `gun`. A human or AI category always wins. Run a rescan after upgrading to fill them in.
- AI suggestions (via MCP) show dashed and purple. Accept or reject them per tag, per asset, or for the whole basket. **Review → AI suggestions** lists everything waiting.
- With assets in the basket you can bulk **Tag** / **Untag** them.

## AI agents (MCP)

`serve` also hosts an MCP server at `http://127.0.0.1:7420/mcp`. Agents can search, look at previews (images, animation contact sheets, waveforms, batch grids), read licenses, classify assets, suggest licenses, manage boards (for example, shortlist candidates on a board for you to review), and vendor assets or a whole board into a project folder. `vendor_assets` can also convert audio on the way (for example 24-bit WAV to 16-bit for libGDX, or to OGG), which needs ffmpeg on `PATH` or `GAB_FFMPEG` set to its path. `get_collection` lists a pack's folders with counts. Search notes explain unknown filters and why a search came back empty. Likes, hiding and license confirmation stay human-only.

```powershell
claude mcp add --transport http assets http://127.0.0.1:7420/mcp
```

For clients that launch a server themselves (stdio), build the launcher once and point the client at it. It uses the same database and doesn't scan:

```powershell
.\gradlew installDist
claude mcp add assets -- "$PWD\build\install\game-asset-browser\bin\game-asset-browser.bat" mcp
```

To classify a whole pack, use the `classify_collection` prompt with a collection id (from `list_collections`). Then review the results under **Review → AI suggestions**.

## Development

```powershell
.\gradlew test -PskipUi          # backend tests, skipping the UI build
.\gradlew run -PskipUi --args=serve
cd ui; npm run dev               # UI with hot reload on :5173, proxying /api to :7420
```

## License

MIT. See [LICENSE](LICENSE).
