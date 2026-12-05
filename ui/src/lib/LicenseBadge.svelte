<script>
  import { licenseShort, STATUS_LABEL } from './api.js';

  /** level: green | blue | amber | red; status: confirmed | detected | review | suggested | default | unknown */
  let { spdx = null, level = 'red', status = 'unknown', compact = false } = $props();
  const pending = $derived(status === 'review' || status === 'suggested');
</script>

<span class="badge {level}" class:compact title={`${spdx ?? 'No license found'} · ${STATUS_LABEL[status] ?? status}`}>
  <span class="dot"></span>
  {#if !compact}
    <span class="name">{licenseShort(spdx)}</span>
    {#if status === 'confirmed'}<span class="mark" aria-label="confirmed">✓</span>{:else if pending}<span class="mark" aria-label="needs review">?</span>{/if}
  {/if}
</span>

<style>
  .badge {
    --c: var(--lic-red);
    display: inline-flex; align-items: center; gap: 5px; white-space: nowrap;
    border: 1px solid color-mix(in srgb, var(--c) 45%, transparent);
    background: color-mix(in srgb, var(--c) 12%, transparent);
    color: var(--text); border-radius: 999px; padding: 0 8px; font-size: 11px; line-height: 18px;
  }
  .badge.compact { padding: 0; border: none; background: none; }
  .green { --c: var(--lic-green); }
  .blue { --c: var(--lic-blue); }
  .amber { --c: var(--lic-amber); }
  .red { --c: var(--lic-red); }
  .dot { width: 8px; height: 8px; border-radius: 50%; background: var(--c); flex: none; }
  .mark { color: var(--c); font-weight: 700; }
</style>
