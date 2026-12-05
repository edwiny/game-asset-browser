<script>
  import { api, cached, STATUS_LABEL, licenseShort } from './api.js';
  import LicenseBadge from './LicenseBadge.svelte';

  /** Shows and edits the effective license of a collection. */
  let { collectionId, onchange } = $props();

  let lic = $state(null);
  let editing = $state(false);
  let showText = $state(false);
  let text = $state(null);
  let catalog = $state([]);
  let error = $state('');
  let busy = $state(false);

  // Editor fields
  let spdx = $state('');
  let name = $state('');
  let attribution = $state('');
  let flags = $state({});

  const FLAG_LABELS = [
    ['commercialOk', 'Commercial use allowed'],
    ['modificationOk', 'Modification allowed'],
    ['attributionRequired', 'Attribution required'],
    ['noRedistribution', 'No redistribution of the files'],
    ['noExtraction', 'Players must not be able to extract'],
    ['noLogoUse', 'Not for logos / trademarks'],
    ['noNft', 'No NFTs'],
  ];

  async function load(id) {
    error = '';
    showText = false;
    text = null;
    editing = false;
    lic = await api.license(id);
  }

  $effect(() => { load(collectionId); });

  const eff = $derived(lic?.effective ?? null);
  const level = $derived(eff?.level ?? 'red');
  const others = $derived(lic ? lic.records.filter((r) => r.id !== eff?.id) : []);
  const hasFile = $derived(lic?.records.some((r) => r.origin === 'detected' || r.sourceFile));

  async function act(fn) {
    busy = true; error = '';
    try {
      lic = await fn();
      editing = false;
      onchange?.(lic);
    } catch (e) { error = e.message; } finally { busy = false; }
  }

  async function startEdit() {
    catalog = await cached.catalog();
    spdx = eff?.spdx ?? '';
    name = eff?.spdx === 'LicenseRef-custom' ? eff?.name ?? '' : '';
    attribution = eff?.attributionText ?? '';
    flags = { ...(eff?.flags ?? {}) };
    editing = true;
  }

  function pick(id) {
    spdx = id;
    const c = catalog.find((x) => x.spdx === id);
    if (c && id !== 'LicenseRef-custom') flags = { ...c.flags };
  }

  function save() {
    const custom = spdx === 'LicenseRef-custom' || !catalog.some((c) => c.spdx === spdx);
    act(() => api.setLicense(collectionId, {
      spdx, name: custom ? name || null : null, attributionText: attribution || null, flags: custom || flagsChanged() ? flags : null,
    }));
  }

  function flagsChanged() {
    const c = catalog.find((x) => x.spdx === spdx);
    return !c || FLAG_LABELS.some(([k]) => (c.flags[k] ?? null) !== (flags[k] ?? null));
  }

  function cycle(k) {
    // unknown → yes → no → unknown
    const v = flags[k];
    flags = { ...flags, [k]: v == null ? true : v ? false : null };
  }

  async function toggleText() {
    showText = !showText;
    if (showText && text == null) text = (await api.licenseText(collectionId)) ?? '(license file not readable)';
  }
</script>

{#if lic}
  <div class="lic">
    <div class="row">
      <LicenseBadge spdx={eff?.spdx} {level} status={lic.status} />
      <span class="status {lic.status}">{STATUS_LABEL[lic.status] ?? lic.status}</span>
    </div>
    {#if eff}
      <div class="name">{eff.name}</div>
      {#if eff.warnings.length}
        <ul class="warn">{#each eff.warnings as w}<li>{w}</li>{/each}</ul>
      {/if}
      {#if eff.attributionText}<div class="muted small">Credit: <strong>{eff.attributionText}</strong></div>{/if}
      {#if eff.rationale}<div class="muted small">{eff.origin === 'ai' ? 'AI: ' : ''}{eff.rationale}</div>{/if}
      {#if eff.sourceFile}<div class="muted small file" title={eff.sourceFile}>From {eff.sourceFile.split(/[\\/]/).pop()}</div>{/if}
    {:else}
      <div class="muted small">No license file found and no default for this source. Check the store page or the pack's readme.</div>
    {/if}

    {#if !editing}
      <div class="buttons">
        {#if eff && lic.status !== 'confirmed'}
          <button class="primary" disabled={busy} onclick={() => act(() => api.confirmLicense(collectionId))} title="Accept this license as correct">Confirm</button>
        {/if}
        <button disabled={busy} onclick={startEdit}>{eff ? 'Change…' : 'Set license…'}</button>
        {#if lic.records.some((r) => r.origin === 'human')}
          <button disabled={busy} onclick={() => act(() => api.clearLicense(collectionId))} title="Remove your decision; use detection and defaults again">Revert to automatic</button>
        {/if}
        {#if hasFile}<button onclick={toggleText}>{showText ? 'Hide text' : 'View text'}</button>{/if}
      </div>
    {:else}
      <div class="editor">
        <label>License
          <select value={spdx} onchange={(e) => pick(e.currentTarget.value)}>
            <option value="" disabled>Choose…</option>
            {#each catalog as c (c.spdx)}<option value={c.spdx}>{c.name}</option>{/each}
          </select>
        </label>
        {#if spdx === 'LicenseRef-custom'}
          <label>Name <input type="text" bind:value={name} placeholder="e.g. Epic Stock Media EULA" /></label>
        {/if}
        <label>Credit line <input type="text" bind:value={attribution} placeholder="Required attribution, if any" /></label>
        <div class="flags">
          {#each FLAG_LABELS as [k, label]}
            <button class="flag" onclick={() => cycle(k)} title="Click to cycle: unknown → yes → no">
              <span class="v {flags[k] === true ? 'yes' : flags[k] === false ? 'no' : ''}">{flags[k] === true ? '✓' : flags[k] === false ? '✕' : '?'}</span>
              {label}
            </button>
          {/each}
        </div>
        <div class="buttons">
          <button class="primary" disabled={!spdx || busy} onclick={save}>Save</button>
          <button onclick={() => (editing = false)}>Cancel</button>
        </div>
      </div>
    {/if}
    {#if error}<div class="error small">{error}</div>{/if}

    {#if showText}<pre class="text">{text ?? 'Loading…'}</pre>{/if}

    {#if others.length && !editing}
      <details>
        <summary class="muted small">Other claims ({others.length})</summary>
        <ul class="others">
          {#each others as r (r.id)}
            <li><span class="origin">{r.origin}</span> {licenseShort(r.spdx)}{#if r.confidence != null} · {Math.round(r.confidence * 100)}%{/if}{#if r.rationale} · <span class="muted">{r.rationale}</span>{/if}</li>
          {/each}
        </ul>
      </details>
    {/if}
  </div>
{/if}

<style>
  .lic { display: flex; flex-direction: column; gap: 6px; }
  .row { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
  .status { font-size: 11px; color: var(--muted); }
  .status.review, .status.suggested { color: var(--lic-amber); font-weight: 600; }
  .status.unknown { color: var(--lic-red); font-weight: 600; }
  .status.confirmed { color: var(--lic-green); }
  .name { font-weight: 600; }
  .small { font-size: 12px; }
  .file { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .warn { margin: 0; padding-left: 18px; font-size: 12px; color: var(--warn); }
  .buttons { display: flex; gap: 6px; flex-wrap: wrap; }
  .primary { background: var(--accent); border-color: var(--accent); color: var(--accent-text); }
  .editor { display: flex; flex-direction: column; gap: 6px; }
  .editor label { display: flex; flex-direction: column; gap: 2px; font-size: 12px; color: var(--muted); }
  .flags { display: flex; flex-direction: column; gap: 2px; }
  .flag { display: flex; gap: 8px; align-items: center; background: none; border: none; padding: 2px 0; text-align: left; font-size: 12px; }
  .v { width: 18px; height: 18px; border-radius: 4px; display: grid; place-items: center; border: 1px solid var(--border); font-size: 11px; color: var(--muted); }
  .v.yes { background: var(--lic-green); border-color: var(--lic-green); color: #fff; }
  .v.no { background: var(--lic-red); border-color: var(--lic-red); color: #fff; }
  .text { max-height: 260px; overflow: auto; white-space: pre-wrap; font-size: 11px; background: var(--panel-2); padding: 8px; border-radius: 6px; margin: 0; }
  .others { margin: 4px 0 0; padding-left: 18px; font-size: 12px; }
  .origin { font-size: 10px; text-transform: uppercase; color: var(--muted); }
  .error { color: var(--lic-red); }
</style>
