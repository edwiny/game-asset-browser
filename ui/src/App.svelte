<script>
  import { SvelteSet } from 'svelte/reactivity';
  import { api, prefs, rawUrl, BROWSER_AUDIO } from './lib/api.js';
  import Sidebar from './lib/Sidebar.svelte';
  import Grid from './lib/Grid.svelte';
  import Detail from './lib/Detail.svelte';
  import VendorBox from './lib/VendorBox.svelte';
  import Facets from './lib/Facets.svelte';
  import LicenseBadge from './lib/LicenseBadge.svelte';
  import LicensePanel from './lib/LicensePanel.svelte';
  import LicenseQueue from './lib/LicenseQueue.svelte';
  import AddToBoard from './lib/AddToBoard.svelte';
  import { focusOnMount } from './lib/actions.js';

  const KIND_FILTERS = [
    { id: 'media', label: 'All media', kinds: '' },
    { id: 'images', label: 'Images', kinds: 'image,vector,source' },
    { id: 'anim', label: 'Animations', kinds: 'animation' },
    { id: 'audio', label: 'Audio', kinds: 'audio' },
    { id: 'fonts', label: 'Fonts', kinds: 'font' },
    { id: 'other', label: 'Other', kinds: 'doc,archive,other,model' },
  ];
  const PAGE = 120;

  let query = $state('');
  let kindFilter = $state(prefs.get('kindFilter', 'media'));
  let sort = $state('relevance');
  let collection = $state(null);
  let hoverPlay = $state(prefs.get('hoverPlay', true));

  /** Review views: 'ai' | 'unclassified' | 'licenses' | null (normal browsing). */
  let view = $state(null);
  let facets = $state(null);
  let collectionLicenseOpen = $state(false);
  let renaming = $state(false);
  let renameValue = $state('');
  let bulkTag = $state('');
  let bulkMessage = $state('');

  /** Boards: the list for the sidebar and pickers, and the open board (or null). */
  let boards = $state([]);
  let board = $state(null);
  /** Every asset id on the open board, in board order (the grid may hold only the first page). */
  let boardAssetIds = $state([]);
  let boardRenaming = $state(false);
  let boardRenameValue = $state('');

  let items = $state([]);
  let total = $state(0);
  let loading = $state(false);
  let error = $state('');
  let selectedIndex = $state(-1);
  let columns = $state(1);
  const basket = new SvelteSet();

  let status = $state(null);
  let sources = $state([]);
  let searchInput;
  let detail = $state();

  const selected = $derived(selectedIndex >= 0 ? items[selectedIndex] : null);
  const kinds = $derived(KIND_FILTERS.find((k) => k.id === kindFilter)?.kinds ?? '');
  /** Separate from `board` so refreshing the board's counts doesn't re-run the search. */
  const boardId = $derived(board?.id ?? null);

  $effect(() => prefs.set('kindFilter', kindFilter));
  $effect(() => prefs.set('hoverPlay', hoverPlay));

  // ---- search ----------------------------------------------------------------------------
  let controller = null;
  let debounce = null;
  let requestSeq = 0;

  async function runSearch(offset = 0) {
    controller?.abort();
    controller = new AbortController();
    const seq = ++requestSeq;
    loading = true;
    error = '';
    try {
      const res = await api.search({ q: query, kinds, collection: collection?.id, board: boardId, sort, offset, limit: PAGE, facets: offset === 0 }, controller.signal);
      if (seq !== requestSeq) return;
      total = res.total;
      if (offset === 0) {
        setAnchor(-1); // indexes now point at different assets
        items = res.items;
        facets = res.facets ?? null;
        selectedIndex = res.items.length ? 0 : -1;
      } else {
        items = [...items, ...res.items];
      }
    } catch (e) {
      if (e.name !== 'AbortError') error = e.message;
    } finally {
      if (seq === requestSeq) loading = false;
    }
  }

  $effect(() => {
    // Re-run when any search input changes.
    void query; void kinds; void sort; void collection; void boardId;
    clearTimeout(debounce);
    debounce = setTimeout(() => runSearch(0), 160);
    return () => clearTimeout(debounce);
  });

  function loadMore() {
    if (!loading && items.length < total) runSearch(items.length);
  }

  // ---- status / sources ------------------------------------------------------------------
  let wasRunning = false;
  async function refreshStatus() {
    try {
      status = await api.status();
      if (wasRunning && !status.scan.running) {
        sources = await api.sources();
        runSearch(0);
      }
      wasRunning = status.scan.running;
    } catch { /* server restarting */ }
  }

  $effect(() => {
    api.sources().then((s) => (sources = s)).catch(() => {});
    refreshBoards();
    refreshStatus();
    const t = setInterval(refreshStatus, 2500);
    return () => clearInterval(t);
  });

  async function rescan() {
    await api.scan();
    wasRunning = true;
    refreshStatus();
  }

  // ---- hover-to-play audio ---------------------------------------------------------------
  const hoverAudio = typeof Audio !== 'undefined' ? new Audio() : null;
  let hoverTimer = null;

  function onHover(item) {
    clearTimeout(hoverTimer);
    if (!hoverPlay || !hoverAudio || item.kind !== 'audio' || !BROWSER_AUDIO.has(item.ext)) return;
    hoverTimer = setTimeout(() => {
      detail?.stopAudio?.();
      hoverAudio.src = rawUrl(item.fileId);
      hoverAudio.currentTime = 0;
      hoverAudio.play().catch(() => {});
    }, 120);
  }

  function onLeave() {
    clearTimeout(hoverTimer);
    hoverAudio?.pause();
  }

  // ---- actions ---------------------------------------------------------------------------
  async function like(item, delta) {
    if (!item) return;
    const r = await api.like(item.id, delta, query || null);
    const i = items.findIndex((x) => x.id === item.id);
    if (i >= 0) items[i] = { ...items[i], likes: r.likes };
    detail?.refresh?.();
  }

  // ---- explorer-style range selection ------------------------------------------------------
  // A plain click or arrow move sets the anchor; Shift+click / Shift+arrow puts everything from the anchor to the
  // current asset in the basket. Moving back towards the anchor shrinks the range, but only takes out assets this
  // range added, so whatever was in the basket before (other searches, Ctrl-clicks) stays.
  let anchor = -1;
  let rangeAdded = new Set();

  function setAnchor(i) {
    anchor = i;
    rangeAdded = new Set();
  }

  function extendRange(from, to) {
    if (anchor < 0 || anchor >= items.length) setAnchor(from >= 0 ? from : to);
    const [lo, hi] = anchor <= to ? [anchor, to] : [to, anchor];
    const inRange = new Set(items.slice(lo, hi + 1).map((x) => x.id));
    for (const id of rangeAdded) {
      if (!inRange.has(id)) { basket.delete(id); rangeAdded.delete(id); }
    }
    for (const id of inRange) {
      if (!basket.has(id)) { basket.add(id); rangeAdded.add(id); }
    }
  }

  function select(i, event) {
    if (event?.shiftKey) {
      extendRange(selectedIndex, i);
    } else {
      if (event?.ctrlKey || event?.metaKey) {
        const id = items[i].id;
        basket.has(id) ? basket.delete(id) : basket.add(id);
      }
      setAnchor(i);
    }
    selectedIndex = i;
  }

  const REVIEW_QUERY = { ai: 'is:ai-pending', unclassified: 'is:unclassified' };

  function leaveReview() {
    if (!view) return;
    if (Object.values(REVIEW_QUERY).includes(query.trim())) query = '';
    view = null;
  }

  function filterCollection(c) {
    leaveReview();
    board = null;
    collection = c ? sources.flatMap((s) => s.collections).find((x) => x.id === c.id) ?? c : null;
    collectionLicenseOpen = false;
    renaming = false;
    selectedIndex = -1;
  }

  function openReview(v) {
    view = v;
    collection = null;
    board = null;
    if (REVIEW_QUERY[v]) query = REVIEW_QUERY[v];
  }

  // ---- boards ----------------------------------------------------------------------------
  async function refreshBoards() {
    try {
      boards = await api.boards();
      if (board) {
        const fresh = boards.find((b) => b.id === board.id);
        if (!fresh) closeBoard();
        else board = fresh;
      }
    } catch { /* server restarting */ }
  }

  async function loadBoardIds() {
    if (!board) { boardAssetIds = []; return; }
    const id = board.id;
    const d = await api.board(id);
    if (board?.id === id) boardAssetIds = d.assetIds;
  }

  /** Opens a board (a board object or an id). */
  function openBoard(b) {
    const found = boards.find((x) => x.id === (typeof b === 'object' ? b.id : b));
    if (!found) return;
    leaveReview();
    collection = null;
    board = found;
    boardRenaming = false;
    selectedIndex = -1;
    loadBoardIds();
  }

  function closeBoard() {
    board = null;
    boardAssetIds = [];
    boardRenaming = false;
    selectedIndex = -1;
  }

  /** After items were added to or removed from board `boardId`: refresh counts, and the grid if that board is open. */
  async function boardsChanged(boardId) {
    await refreshBoards();
    if (board && board.id === boardId) {
      loadBoardIds();
      runSearch(0);
    }
  }

  async function saveBoardRename() {
    try {
      const b = await api.updateBoard(board.id, { name: boardRenameValue });
      boardRenaming = false;
      board = b;
      refreshBoards();
    } catch (e) {
      error = e.message;
    }
  }

  async function deleteBoard() {
    if (!confirm(`Delete the board “${board.name}”? The assets stay in the library; only the board is removed.`)) return;
    await api.deleteBoard(board.id);
    closeBoard();
    refreshBoards();
  }

  async function removeFromOpenBoard(ids) {
    if (!board || !ids.length) return;
    const r = await api.removeFromBoard(board.id, ids);
    ids.forEach((id) => basket.delete(id));
    bulkMessage = `Removed ${r.count} from ${board.name}`;
    setTimeout(() => (bulkMessage = ''), 3000);
    boardsChanged(board.id);
  }

  function addedToBoard(b, r) {
    bulkMessage = r.created
      ? `Created “${b.name}” with ${r.added}`
      : `Added ${r.added} to ${b.name}` + (r.alreadyOnBoard ? ` (${r.alreadyOnBoard} already there)` : '');
    setTimeout(() => (bulkMessage = ''), 3000);
    boardsChanged(b.id);
    detail?.refresh?.();
  }

  function addFilter(term) {
    if (!query.split(/\s+/).includes(term)) query = (query.trim() + ' ' + term).trim();
  }

  async function refreshSources() {
    sources = await api.sources();
    if (collection) collection = sources.flatMap((s) => s.collections).find((x) => x.id === collection.id) ?? collection;
  }

  async function saveRename() {
    const c = await api.renameCollection(collection.id, renameValue);
    renaming = false;
    collection = { ...collection, ...c };
    await refreshSources();
    runSearch(0);
  }

  /** Keeps a grid card in sync after tags/category/hidden change in the detail panel. */
  function onAssetUpdated(a) {
    const i = items.findIndex((x) => x.id === a.id);
    if (i >= 0) items[i] = { ...items[i], category: a.category, tags: a.tags.map((t) => t.name), aiPending: a.aiPending };
    refreshStatus();
  }

  const splitTags = (s) => s.split(',').map((t) => t.trim()).filter(Boolean);

  async function bulk(kind) {
    const ids = [...basket];
    try {
      let r;
      if (kind === 'tag') r = await api.bulkTags(ids, splitTags(bulkTag), []);
      else if (kind === 'untag') r = await api.bulkTags(ids, [], splitTags(bulkTag));
      else r = await api.bulkReview(ids, kind === 'accept');
      bulkMessage = `Updated ${r.count}`;
      if (kind === 'tag' || kind === 'untag') bulkTag = '';
      runSearch(0);
      detail?.refresh?.();
      refreshStatus();
    } catch (e) {
      bulkMessage = e.message;
    }
    setTimeout(() => (bulkMessage = ''), 3000);
  }

  function onKey(e) {
    const tag = e.target?.tagName;
    const typing = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT';
    if (e.key === '/' && !typing) {
      e.preventDefault();
      searchInput?.focus();
      return;
    }
    if (typing) {
      if (e.key === 'Escape') e.target.blur();
      if (e.key === 'ArrowDown' && tag === 'INPUT' && e.target === searchInput) { e.target.blur(); e.preventDefault(); }
      return;
    }
    const n = items.length;
    const move = (d) => {
      e.preventDefault();
      if (!n) return;
      const from = selectedIndex;
      selectedIndex = Math.min(n - 1, Math.max(0, (selectedIndex < 0 ? 0 : selectedIndex) + d));
      if (e.shiftKey) extendRange(from, selectedIndex);
      else setAnchor(selectedIndex);
      if (selectedIndex > n - columns * 3) loadMore();
    };
    switch (e.key) {
      case 'ArrowRight': return move(1);
      case 'ArrowLeft': return move(-1);
      case 'ArrowDown': return move(columns);
      case 'ArrowUp': return move(-columns);
      case ' ': e.preventDefault(); detail?.togglePlay?.(); return;
      case 'l': case 'L': like(selected, e.shiftKey ? -1 : 1); return;
      case 'v': case 'V': detail?.copyVendor?.(); return;
      case 'b': case 'B':
        if (selected) basket.has(selected.id) ? basket.delete(selected.id) : basket.add(selected.id);
        return;
      case 'Delete':
        if (board && selected) { e.preventDefault(); removeFromOpenBoard([selected.id]); }
        return;
    }
  }
</script>

<svelte:window onkeydown={onKey} />

<div class="app">
  <header>
    <div class="brand" title="Game Asset Browser">
      <svg viewBox="0 0 16 16" width="18" height="18" aria-hidden="true">
        <rect x="1" y="1" width="6" height="6" rx="1" fill="#7c9cff" /><rect x="9" y="1" width="6" height="6" rx="1" fill="#ff8fa3" />
        <rect x="1" y="9" width="6" height="6" rx="1" fill="#ffd36e" /><rect x="9" y="9" width="6" height="6" rx="1" fill="#78e0b4" />
      </svg>
    </div>
    <input
      class="search"
      type="search"
      placeholder="Search assets…  (/ to focus · kind:audio dur<2s tag:ui category:sfx license:commercial is:liked)"
      bind:value={query}
      bind:this={searchInput}
    />
    <div class="kinds" role="group" aria-label="Kind filter">
      {#each KIND_FILTERS as k}
        <button class:on={kindFilter === k.id} onclick={() => (kindFilter = k.id)}>{k.label}</button>
      {/each}
    </div>
    <select bind:value={sort} aria-label="Sort">
      <option value="relevance">Best match</option>
      <option value="likes">Most liked</option>
      <option value="name">Name</option>
      <option value="newest">Newest</option>
      <option value="duration">Duration</option>
    </select>
    <label class="toggle" title="Play sounds when hovering over them">
      <input type="checkbox" bind:checked={hoverPlay} /> Hover play
    </label>
  </header>

  <div class="body">
    <Sidebar {sources} active={collection} onselect={filterCollection} review={status?.review} {view} onreview={openReview}
             {boards} activeBoard={board} onboard={openBoard} onboardcreated={async (b) => { await refreshBoards(); openBoard(b); }} />

    <main>
      {#if view === 'licenses'}
        <LicenseQueue onopen={filterCollection} onchange={() => { refreshSources(); refreshStatus(); }} />
      {:else}
      {#if collection}
        <div class="collbar">
          {#if renaming}
            <form class="rename" onsubmit={(e) => { e.preventDefault(); saveRename(); }}>
              <input type="text" bind:value={renameValue} use:focusOnMount aria-label="Collection name" placeholder={collection.detectedName ?? collection.name} />
              <button type="submit">Save</button>
              {#if collection.detectedName}<button type="button" onclick={() => { renameValue = ''; saveRename(); }} title="Use the name detected from the folder">Reset</button>{/if}
              <button type="button" onclick={() => (renaming = false)}>Cancel</button>
            </form>
          {:else}
            <h3 title={collection.relPath}>{collection.name}</h3>
            <button class="icon" onclick={() => { renameValue = collection.name; renaming = true; }} title="Rename collection">✎</button>
          {/if}
          <button class="licbtn" onclick={() => (collectionLicenseOpen = !collectionLicenseOpen)} aria-expanded={collectionLicenseOpen}>
            <LicenseBadge spdx={collection.license} level={collection.licenseLevel} status={collection.licenseStatus} />
            <span class="muted">{collectionLicenseOpen ? '▾' : '▸'}</span>
          </button>
          <span class="grow"></span>
          <button class="icon" aria-label="Clear collection filter" onclick={() => filterCollection(null)}>×</button>
        </div>
        {#if collectionLicenseOpen}
          <div class="collpanel"><LicensePanel collectionId={collection.id} onchange={() => { refreshSources(); refreshStatus(); runSearch(0); }} /></div>
        {/if}
      {/if}
      {#if board}
        <div class="collbar boardbar">
          {#if boardRenaming}
            <form class="rename" onsubmit={(e) => { e.preventDefault(); saveBoardRename(); }}>
              <input type="text" bind:value={boardRenameValue} use:focusOnMount maxlength="100" aria-label="Board name" />
              <button type="submit" disabled={!boardRenameValue.trim()}>Save</button>
              <button type="button" onclick={() => (boardRenaming = false)}>Cancel</button>
            </form>
          {:else}
            <span class="muted">Board</span>
            <h3 title={board.description ?? ''}>{board.name}</h3>
            <button class="icon" onclick={() => { boardRenameValue = board.name; boardRenaming = true; }} title="Rename board">✎</button>
          {/if}
          <span class="grow"></span>
          <button onclick={deleteBoard} title="Delete this board (the assets stay in the library)">Delete board</button>
          <button class="icon" aria-label="Close board" onclick={closeBoard}>×</button>
        </div>
        {#if board.description}<div class="boarddesc muted">{board.description}</div>{/if}
        {#if boardAssetIds.length}
          <div class="boardvendor" title="Vendor every asset on this board">
            <VendorBox assetIds={boardAssetIds} compact />
          </div>
        {/if}
      {/if}
      <div class="resultbar">
        {#if view}<span class="chip">Review: {view === 'ai' ? 'AI suggestions' : 'Unclassified'} <button aria-label="Leave review" onclick={() => filterCollection(null)}>×</button></span>{/if}
        <span class="muted total">{total.toLocaleString()} asset{total === 1 ? '' : 's'}{loading ? ' · loading…' : ''}</span>
        {#if view === 'ai' && total > 0}<span class="muted hint">Accept or reject per asset in the panel, or basket several for bulk review.</span>{/if}
        {#if board && !loading && total === 0 && !query.trim()}<span class="muted hint">This board is empty. Add assets from the detail panel, or basket several (Shift+arrows, Shift-click, Ctrl-click or B) and use “Add to board”.</span>{/if}
        {#if board && total > 0}<span class="muted hint">Delete removes the selected asset from this board.</span>{/if}
        {#if error}<span class="error">{error}</span>{/if}
      </div>
      <Facets {facets} onfilter={addFilter} />
      <Grid
        {items}
        {selectedIndex}
        {basket}
        onselect={select}
        onhover={onHover}
        onleave={onLeave}
        onmore={loadMore}
        bind:columns
      />
      {/if}
    </main>

    <aside class="detail">
      {#if selected}
        <Detail bind:this={detail} summary={selected} {query} onlike={(d) => like(selected, d)} onfilter={filterCollection} onplay={onLeave} onupdated={onAssetUpdated}
                {boards} onopenboard={openBoard} onboardschange={boardsChanged} />
      {:else}
        <div class="empty muted">
          {#if status && status.counts && Object.keys(status.counts).length === 0}
            {status.scan.running ? 'Scanning your library…' : 'No assets indexed yet.'}
          {:else}
            Select an asset to preview it.
          {/if}
        </div>
      {/if}
    </aside>
  </div>

  <footer>
    {#if basket.size}
      <div class="basket">
        <strong>Basket: {basket.size}</strong>
        <VendorBox assetIds={[...basket]} compact />
        <form class="bulk" onsubmit={(e) => { e.preventDefault(); bulk('tag'); }}>
          <input type="text" bind:value={bulkTag} placeholder="tag, tag…" aria-label="Tags for basket" />
          <button type="submit" disabled={!bulkTag.trim()}>Tag</button>
          <button type="button" disabled={!bulkTag.trim()} onclick={() => bulk('untag')}>Untag</button>
        </form>
        {#if view === 'ai' || items.some((i) => basket.has(i.id) && i.aiPending)}
          <button onclick={() => bulk('accept')} title="Accept AI suggestions on every basket asset">Accept AI</button>
          <button onclick={() => bulk('reject')} title="Reject AI suggestions on every basket asset">Reject AI</button>
        {/if}
        <AddToBoard {boards} assetIds={[...basket]} exclude={board ? [board.id] : []} onadded={addedToBoard} />
        {#if board}<button onclick={() => removeFromOpenBoard([...basket])} title={`Remove the basket assets from ${board.name}`}>Remove from board</button>{/if}
        {#if bulkMessage}<span class="muted msg">{bulkMessage}</span>{/if}
        <button onclick={() => { basket.clear(); setAnchor(selectedIndex); }}>Clear</button>
      </div>
    {:else}
      <span class="muted">
        {#if bulkMessage}{bulkMessage} · {/if}Shift+arrows or Shift-click select a range into the basket · Ctrl-click or B toggles one · ←↑→↓ move · Space play · L like · V copy vendor snippet
      </span>
    {/if}
    <span class="scan">
      {#if status?.scan}
        {#if status.scan.running}
          Scan: {status.scan.phase}
          {#if status.scan.phase === 'metadata'}{status.scan.metaDone}/{status.scan.metaTotal}{:else if status.scan.phase === 'hashing'}{status.scan.hashDone}/{status.scan.hashTotal}{:else}· {status.scan.filesSeen.toLocaleString()} files{/if}
        {:else}
          <span class="muted" title={status.scan.errors?.join('\n')}>{status.scan.lastSummary ?? 'Not scanned yet'}</span>
        {/if}
      {/if}
      <button onclick={rescan} disabled={status?.scan?.running}>Rescan</button>
    </span>
  </footer>
</div>

<style>
  .app { display: grid; grid-template-rows: auto 1fr auto; height: 100%; }
  header {
    display: flex; gap: 10px; align-items: center; padding: 8px 12px;
    background: var(--panel); border-bottom: 1px solid var(--border);
  }
  .brand { display: flex; }
  .search { flex: 1; min-width: 200px; padding: 7px 10px; font-size: 14px; }
  .kinds { display: flex; gap: 4px; flex-wrap: wrap; }
  .toggle { display: flex; gap: 4px; align-items: center; white-space: nowrap; color: var(--muted); }
  .body { display: grid; grid-template-columns: 240px 1fr 380px; min-height: 0; }
  main { display: flex; flex-direction: column; min-width: 0; min-height: 0; }
  .resultbar { display: flex; gap: 10px; align-items: center; padding: 6px 12px; min-height: 34px; }
  .chip {
    display: inline-flex; gap: 6px; align-items: center; background: var(--panel-2);
    border: 1px solid var(--border); border-radius: 999px; padding: 1px 4px 1px 10px;
  }
  .chip button { border: none; background: none; padding: 0 6px; }
  .error { color: var(--like); }
  .hint { font-size: 12px; }
  .total { white-space: nowrap; }
  .collbar { display: flex; gap: 8px; align-items: center; padding: 8px 12px 0; }
  .collbar h3 { margin: 0; font-size: 15px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .collbar .icon { border: none; background: none; padding: 0 4px; color: var(--muted); }
  .collbar .licbtn { display: inline-flex; gap: 4px; align-items: center; background: none; border: none; padding: 0; }
  .rename { display: flex; gap: 4px; }
  .rename input { width: 280px; }
  .grow { flex: 1; }
  .boardbar h3 { min-width: 0; }
  .boarddesc { padding: 2px 12px 0; font-size: 12px; }
  .boardvendor { padding: 6px 12px 0; }
  .collpanel { margin: 8px 12px 0; padding: 10px; border: 1px solid var(--border); border-radius: 8px; background: var(--panel); max-width: 560px; }
  .bulk { display: flex; gap: 4px; }
  .bulk input { width: 140px; }
  .detail { border-left: 1px solid var(--border); background: var(--panel); overflow: auto; min-height: 0; }
  .empty { padding: 40px 20px; text-align: center; }
  footer {
    display: flex; justify-content: space-between; align-items: center; gap: 12px;
    padding: 6px 12px; background: var(--panel); border-top: 1px solid var(--border); min-height: 40px; min-width: 0;
  }
  .basket { display: flex; flex-wrap: wrap; gap: 6px 10px; align-items: center; min-width: 0; }
  .basket .msg { white-space: nowrap; }
  .scan { display: flex; gap: 10px; align-items: center; white-space: nowrap; }

  @media (max-width: 1100px) {
    .body { grid-template-columns: 200px 1fr 320px; }
  }
  @media (max-width: 800px) {
    header { flex-wrap: wrap; }
    .body { grid-template-columns: 1fr; grid-template-rows: 1fr auto; }
    .body :global(nav) { display: none; }
    .detail { border-left: none; border-top: 1px solid var(--border); max-height: 50vh; }
  }
</style>
