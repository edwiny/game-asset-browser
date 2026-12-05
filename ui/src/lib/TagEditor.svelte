<script>
  import { api, cached } from './api.js';

  /** Category, tags and description for one asset, with AI-suggestion review. */
  let { asset, onchange } = $props();

  let newTag = $state('');
  let suggestions = $state([]);
  let categories = $state([]);
  let description = $state('');
  let busy = $state(false);
  let error = $state('');

  $effect(() => { cached.categories().then((c) => (categories = c)); });
  $effect(() => { description = asset.description ?? ''; });

  async function run(fn) {
    busy = true; error = '';
    try { onchange?.(await fn()); } catch (e) { error = e.message; } finally { busy = false; }
  }

  const add = (name) => {
    const t = name.trim();
    if (!t) return;
    newTag = '';
    run(() => api.editTags(asset.id, [t], []));
  };
  const remove = (name) => run(() => api.editTags(asset.id, [], [name]));
  const accept = (name) => run(() => api.editTags(asset.id, [name], []));
  const setCategory = (value) => run(() => api.updateAsset(asset.id, { category: value || null }));
  const saveDescription = () => {
    if ((asset.description ?? '') === description.trim()) return;
    run(() => api.updateAsset(asset.id, { description: description.trim() || null }));
  };

  let suggestTimer;
  function onInput() {
    clearTimeout(suggestTimer);
    const p = newTag.trim();
    suggestTimer = setTimeout(async () => { suggestions = p ? (await api.tags(p)).map((t) => t.name) : []; }, 150);
  }

  const originTitle = { human: 'Added by you', ai: 'AI suggestion: ✓ to keep, × to reject', path: 'From the folder layout' };
</script>

<div class="tags">
  {#if asset.aiPending}
    <div class="pending">
      <span><strong>AI suggestions</strong> (dashed) waiting for review</span>
      <span class="grow"></span>
      <button disabled={busy} onclick={() => run(() => api.review(asset.id, true))}>Accept all</button>
      <button disabled={busy} onclick={() => run(() => api.review(asset.id, false))}>Reject all</button>
    </div>
  {/if}

  <div class="row">
    <label class="cat">
      <span class="muted">Category</span>
      <select value={asset.category ?? ''} onchange={(e) => setCategory(e.currentTarget.value)} disabled={busy}
              class:ai={asset.categoryOrigin === 'ai'} title={asset.categoryOrigin === 'ai' ? 'Suggested by AI' : ''}>
        <option value="">—</option>
        {#each categories as c}<option value={c}>{c}</option>{/each}
      </select>
    </label>
  </div>

  <div class="chips">
    {#each asset.tags as t (t.name)}
      <span class="chip {t.origin}" title={originTitle[t.origin] + (t.confidence != null ? ` (${Math.round(t.confidence * 100)}%)` : '')}>
        {t.name}
        {#if t.origin === 'ai'}<button class="x ok" onclick={() => accept(t.name)} aria-label={`Keep ${t.name}`}>✓</button>{/if}
        <button class="x" onclick={() => remove(t.name)} aria-label={`Remove ${t.name}`}>×</button>
      </span>
    {/each}
    <form onsubmit={(e) => { e.preventDefault(); add(newTag); }}>
      <input type="text" placeholder="+ tag" bind:value={newTag} oninput={onInput} list="tag-suggestions" disabled={busy} aria-label="Add tag" />
      <datalist id="tag-suggestions">{#each suggestions as s}<option value={s}></option>{/each}</datalist>
    </form>
  </div>
  {#if asset.rejectedTags?.length}
    <div class="muted small" title="Removed tags stay removed even if a scan or the AI suggests them again">
      Removed: {asset.rejectedTags.join(', ')}
      <button class="link" onclick={() => run(() => api.editTags(asset.id, asset.rejectedTags, []))}>restore</button>
    </div>
  {/if}

  <textarea rows="2" placeholder="Description (searchable)" bind:value={description} onblur={saveDescription}
            class:ai={asset.descriptionOrigin === 'ai'} title={asset.descriptionOrigin === 'ai' ? 'Written by AI' : ''}></textarea>
  {#if error}<div class="error small">{error}</div>{/if}
</div>

<style>
  .tags { display: flex; flex-direction: column; gap: 6px; }
  .pending {
    display: flex; gap: 6px; align-items: center; flex-wrap: wrap; font-size: 12px; padding: 6px 8px; border-radius: 6px;
    border: 1px dashed var(--ai); background: color-mix(in srgb, var(--ai) 10%, transparent);
  }
  .grow { flex: 1; }
  .row { display: flex; gap: 8px; }
  .cat { display: flex; gap: 8px; align-items: center; font-size: 12px; }
  select.ai, textarea.ai { border-style: dashed; border-color: var(--ai); }
  .chips { display: flex; flex-wrap: wrap; gap: 4px; align-items: center; }
  .chip {
    display: inline-flex; align-items: center; gap: 2px; padding: 0 2px 0 8px; border-radius: 999px; font-size: 12px; line-height: 20px;
    background: var(--panel-2); border: 1px solid var(--border);
  }
  .chip.human { background: color-mix(in srgb, var(--accent) 16%, transparent); border-color: color-mix(in srgb, var(--accent) 45%, transparent); }
  .chip.ai { border: 1px dashed var(--ai); color: var(--ai); }
  .chip.path { color: var(--muted); }
  .x { border: none; background: none; padding: 0 4px; color: var(--muted); line-height: 1; }
  .x:hover { color: var(--text); }
  .x.ok { color: var(--lic-green); }
  form { display: contents; }
  form input { width: 90px; font-size: 12px; padding: 2px 6px; }
  textarea { width: 100%; resize: vertical; font: inherit; font-size: 12px; padding: 4px 6px; }
  .small { font-size: 12px; }
  .link { background: none; border: none; padding: 0; color: var(--accent); font-size: 12px; }
  .error { color: var(--lic-red); }
</style>
