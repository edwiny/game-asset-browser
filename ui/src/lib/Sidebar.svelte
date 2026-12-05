<script>
  import { api } from './api.js';
  import { focusOnMount } from './actions.js';

  /**
   * review: { aiPending, unclassified, licenses }; view: current review view id (or null).
   * boards: board list; activeBoard: the open board (or null); onboard(b) opens one; onboardcreated(b) after "+ New".
   */
  let {
    sources = [], active = null, onselect, review = null, view = null, onreview,
    boards = [], activeBoard = null, onboard, onboardcreated,
  } = $props();
  let filter = $state('');
  let open = $state({});
  let newBoard = $state(null); // null = closed, string = name being typed
  let boardError = $state('');

  async function createBoard() {
    const name = (newBoard ?? '').trim();
    if (!name) return;
    try {
      const b = await api.createBoard(name);
      newBoard = null;
      boardError = '';
      onboardcreated?.(b);
    } catch (e) {
      boardError = e.message;
    }
  }

  // Group each source's collections by category (first path segment) for a compact tree.
  const tree = $derived(
    sources.map((s) => {
      const groups = new Map();
      for (const c of s.collections) {
        if (filter && !c.name.toLowerCase().includes(filter.toLowerCase())) continue;
        const cat = c.category ?? '';
        if (!groups.has(cat)) groups.set(cat, []);
        groups.get(cat).push(c);
      }
      return { ...s, groups: [...groups.entries()], count: s.collections.reduce((n, c) => n + c.assetCount, 0) };
    }),
  );

  const isOpen = (key) => (filter ? true : open[key] ?? true);
  const toggle = (key) => (open = { ...open, [key]: !isOpen(key) });
</script>

<nav>
  <input type="search" placeholder="Filter packs…" bind:value={filter} />
  {#if review}
    <div class="section">Review</div>
    <button class="rv" class:active={view === 'ai'} onclick={() => onreview('ai')} title="Assets with AI suggestions to accept or reject">
      <span class="name">AI suggestions</span><span class="count" class:hot={review.aiPending > 0}>{review.aiPending.toLocaleString()}</span>
    </button>
    <button class="rv" class:active={view === 'licenses'} onclick={() => onreview('licenses')} title="Collections whose license needs a human decision">
      <span class="name">Licenses</span><span class="count" class:hot={review.licenses > 0}>{review.licenses.toLocaleString()}</span>
    </button>
    <button class="rv" class:active={view === 'unclassified'} onclick={() => onreview('unclassified')} title="Assets without a category">
      <span class="name">Unclassified</span><span class="count">{review.unclassified.toLocaleString()}</span>
    </button>
  {/if}
  <div class="section row">
    <span>Boards</span>
    <button class="add" onclick={() => { newBoard = newBoard == null ? '' : null; boardError = ''; }} title="New board" aria-label="New board">+</button>
  </div>
  {#if newBoard != null}
    <form class="newboard" onsubmit={(e) => { e.preventDefault(); createBoard(); }}>
      <input type="text" bind:value={newBoard} placeholder="Board name" maxlength="100" aria-label="New board name" use:focusOnMount
             onkeydown={(e) => e.key === 'Escape' && (newBoard = null)} />
    </form>
    {#if boardError}<div class="err">{boardError}</div>{/if}
  {/if}
  {#each boards as b (b.id)}
    <button class="board" class:active={activeBoard?.id === b.id} onclick={() => onboard(b)} title={b.description ?? b.name}>
      <span class="name">{b.name}</span><span class="count">{b.itemCount.toLocaleString()}</span>
    </button>
  {:else}
    {#if newBoard == null}<div class="hint">Boards are lists you curate: use “Add to board” on an asset or the basket.</div>{/if}
  {/each}
  {#if review}<div class="section">Library</div>{/if}
  <button class="all" class:active={!active && !view && !activeBoard} onclick={() => onselect(null)}>All collections</button>
  {#each tree as s (s.id)}
    <div class="source">
      <button class="head" onclick={() => toggle('s' + s.id)} title={s.rootPath}>
        <span class="caret">{isOpen('s' + s.id) ? '▾' : '▸'}</span>
        <span class="name">{s.name}</span>
        <span class="count">{s.count.toLocaleString()}</span>
      </button>
      {#if isOpen('s' + s.id)}
        {#each s.groups as [cat, cols] (cat)}
          {#if cat}<div class="cat">{cat}</div>{/if}
          {#each cols as c (c.id)}
            <button class="col" class:active={active?.id === c.id} onclick={() => onselect(c)} title={`${c.relPath}
License: ${c.license ?? 'unknown'} (${c.licenseStatus})`}>
              <span class="lic {c.licenseLevel}"></span>
              <span class="name">{c.name}</span>
              {#if c.likes}<span class="likes">♥{c.likes}</span>{/if}
              <span class="count">{c.assetCount.toLocaleString()}</span>
            </button>
          {/each}
        {/each}
      {/if}
    </div>
  {/each}
</nav>

<style>
  nav {
    overflow: auto; border-right: 1px solid var(--border); background: var(--panel);
    padding: 8px; display: flex; flex-direction: column; gap: 2px; min-height: 0;
  }
  input { width: 100%; margin-bottom: 6px; }
  button {
    display: flex; gap: 6px; align-items: center; width: 100%; text-align: left;
    background: none; border: none; border-radius: 5px; padding: 3px 6px;
  }
  button:hover { background: var(--card-hover); }
  button.active { background: var(--accent); color: var(--accent-text); }
  button.active .count, button.active .likes { color: inherit; }
  .all { font-weight: 600; }
  .head { font-weight: 600; margin-top: 6px; }
  .caret { width: 10px; color: var(--muted); }
  .name { flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .count { color: var(--muted); font-size: 11px; font-variant-numeric: tabular-nums; }
  .likes { color: var(--like); font-size: 11px; }
  .cat { color: var(--muted); font-size: 11px; text-transform: uppercase; letter-spacing: 0.04em; padding: 6px 6px 2px 22px; }
  .col { padding-left: 22px; }
  .section { font-size: 11px; text-transform: uppercase; letter-spacing: 0.04em; color: var(--muted); padding: 6px 6px 2px; }
  .section.row { display: flex; align-items: center; justify-content: space-between; }
  .section .add { width: auto; padding: 0 6px; font-size: 14px; line-height: 1; color: var(--muted); }
  .newboard input { margin: 0; }
  .board { padding-left: 12px; }
  .hint { color: var(--muted); font-size: 11px; padding: 2px 6px 4px 12px; }
  .err { color: var(--like); font-size: 11px; padding: 0 6px; }
  .rv .count.hot { color: var(--lic-amber); font-weight: 700; }
  .lic { width: 7px; height: 7px; border-radius: 50%; flex: none; background: var(--lic-red); margin-left: -12px; }
  .lic.green { background: var(--lic-green); }
  .lic.blue { background: var(--lic-blue); }
  .lic.amber { background: var(--lic-amber); }
</style>
