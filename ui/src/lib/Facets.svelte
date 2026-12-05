<script>
  import { licenseShort } from './api.js';

  /** Clickable value counts for the current result set; clicking adds a filter to the query. */
  let { facets = null, onfilter } = $props();

  const groups = $derived(facets ? [
    { key: 'category', label: 'Category', values: facets.category.filter((v) => v.value !== 'none').slice(0, 8), fmt: (v) => v.value },
    { key: 'tag', label: 'Tags', values: facets.tag.slice(0, 10), fmt: (v) => v.value },
    { key: 'license', label: 'License', values: facets.license.slice(0, 6), fmt: (v) => licenseShort(v.value === 'unknown' ? null : v.value) },
  ].filter((g) => g.values.length > 0) : []);

  const term = (key, v) => {
    if (key === 'license' && v.value === 'unknown') return 'license:unknown';
    if (key === 'license') return 'license:' + v.value;
    return `${key}:${v.value}`;
  };
</script>

{#if groups.length}
  <div class="facets">
    {#each groups as g (g.key)}
      <div class="group">
        <span class="label">{g.label}</span>
        {#each g.values as v (v.value)}
          <button onclick={() => onfilter(term(g.key, v))} title={`Add ${term(g.key, v)} to the search`}>
            {g.fmt(v)} <span class="n">{v.count.toLocaleString()}</span>
          </button>
        {/each}
      </div>
    {/each}
  </div>
{/if}

<style>
  .facets { display: flex; flex-wrap: wrap; gap: 4px 16px; padding: 0 12px 6px; }
  .group { display: flex; gap: 4px; align-items: center; flex-wrap: wrap; }
  .label { font-size: 11px; color: var(--muted); text-transform: uppercase; letter-spacing: 0.04em; margin-right: 2px; }
  button { font-size: 11px; padding: 0 7px; line-height: 20px; border-radius: 999px; }
  .n { color: var(--muted); font-variant-numeric: tabular-nums; }
</style>
