<script>
  import { api, STATUS_LABEL } from './api.js';
  import LicenseBadge from './LicenseBadge.svelte';
  import LicensePanel from './LicensePanel.svelte';

  /** Collections whose license is unknown, custom/unreviewed or only AI-suggested. */
  let { onopen, onchange } = $props();

  let items = $state(null);
  let openId = $state(null);

  async function load() { items = await api.licenseQueue(); }
  $effect(() => { load(); });

  function changed() {
    load();
    onchange?.();
  }
</script>

<div class="queue">
  <h3>Licenses to review</h3>
  <p class="muted">
    Collections whose license couldn't be confirmed automatically: custom license files, AI suggestions and packs with no license
    information. Confirm what's right, or set the license from the store page.
  </p>
  {#if items == null}
    <div class="muted">Loading…</div>
  {:else if items.length === 0}
    <div class="done">All collection licenses are settled.</div>
  {:else}
    <ul>
      {#each items as c (c.collectionId)}
        <li class:open={openId === c.collectionId}>
          <div class="row">
            <button class="toggle" onclick={() => (openId = openId === c.collectionId ? null : c.collectionId)} aria-expanded={openId === c.collectionId}>
              <span class="caret">{openId === c.collectionId ? '▾' : '▸'}</span>
              <span class="name">{c.collection}</span>
            </button>
            <span class="muted src">{c.source} · {c.assetCount.toLocaleString()} assets</span>
            <LicenseBadge spdx={c.effective?.spdx} level={c.effective?.level ?? 'red'} status={c.status} />
            <span class="status {c.status}">{STATUS_LABEL[c.status]}</span>
            <button class="link" onclick={() => onopen({ id: c.collectionId, name: c.collection })}>Browse</button>
          </div>
          {#if openId === c.collectionId}
            <div class="panel"><LicensePanel collectionId={c.collectionId} onchange={changed} /></div>
          {/if}
        </li>
      {/each}
    </ul>
  {/if}
</div>

<style>
  .queue { padding: 8px 16px 24px; overflow: auto; min-height: 0; }
  h3 { margin: 4px 0; }
  p { margin: 0 0 12px; max-width: 70ch; font-size: 13px; }
  ul { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 4px; }
  li { border: 1px solid var(--border); border-radius: 8px; background: var(--panel); }
  .row { display: flex; gap: 10px; align-items: center; padding: 6px 10px; flex-wrap: wrap; }
  .toggle { display: flex; gap: 6px; align-items: center; background: none; border: none; padding: 0; flex: 1; min-width: 200px; text-align: left; }
  .caret { color: var(--muted); width: 10px; }
  .name { font-weight: 600; }
  .src { font-size: 12px; }
  .status { font-size: 12px; color: var(--muted); }
  .status.review, .status.suggested { color: var(--lic-amber); }
  .status.unknown { color: var(--lic-red); }
  .link { background: none; border: none; color: var(--accent); padding: 0; }
  .panel { padding: 4px 12px 12px 26px; max-width: 640px; }
  .done { color: var(--lic-green); }
</style>
