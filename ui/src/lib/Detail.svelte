<script>
  import { api, rawUrl, previewUrl, BROWSER_IMAGE, BROWSER_AUDIO, CONVERTIBLE, formatDuration, formatSize, prefs } from './api.js';
  import AudioPlayer from './AudioPlayer.svelte';
  import AnimPlayer from './AnimPlayer.svelte';
  import VendorBox from './VendorBox.svelte';
  import TagEditor from './TagEditor.svelte';
  import LicenseBadge from './LicenseBadge.svelte';
  import LicensePanel from './LicensePanel.svelte';
  import AddToBoard from './AddToBoard.svelte';

  let { summary, query = '', onlike, onfilter, onplay, onupdated, boards = [], onopenboard, onboardschange } = $props();
  let licenseOpen = $state(false);
  /** Boards this asset is on: [{ boardId, name, note }]. */
  let memberships = $state([]);

  async function loadBoards(id) {
    try {
      const m = await api.assetBoards(id);
      if (asset?.id === id || summary.id === id) memberships = m;
    } catch { memberships = []; }
  }

  async function removeFromBoard(m) {
    await api.removeFromBoard(m.boardId, [asset.id]);
    await loadBoards(asset.id);
    onboardschange?.(m.boardId);
  }

  async function addedToBoard(b) {
    await loadBoards(asset.id);
    onboardschange?.(b.id);
  }

  /** A tag/category/license edit returned fresh data: keep the panel and the grid card in sync. */
  function updated(a) {
    if (a && a.id === asset?.id) asset = a;
    onupdated?.(asset);
  }

  async function toggleHidden() {
    updated(await api.updateAsset(asset.id, { hidden: !asset.hidden }));
  }

  let asset = $state(null);
  let chosenId = $state(null);
  let zoom = $state('fit');
  let bg = $state(prefs.get('preview.bg', 'checker'));
  let text = $state('');
  let fontFamily = $state('');
  let sample = $state(prefs.get('font.sample', 'The quick brown fox jumps over the lazy dog 0123456789'));
  let player = $state();
  let anim = $state();
  let vendorBox = $state();
  let loadSeq = 0;

  $effect(() => prefs.set('preview.bg', bg));
  $effect(() => prefs.set('font.sample', sample));

  async function load(id) {
    const seq = ++loadSeq;
    const a = await api.asset(id);
    if (seq !== loadSeq) return;
    asset = a;
    if (chosenId == null || !a.files.some((f) => f.id === chosenId)) chosenId = a.preferredFileId;
  }

  $effect(() => {
    const id = summary.id;
    chosenId = null;
    zoom = 'fit';
    memberships = [];
    load(id);
    loadBoards(id);
  });

  export function refresh() { if (asset) { load(asset.id); loadBoards(asset.id); } }
  export function togglePlay() { player?.toggle?.(); anim?.toggle?.(); }
  export function stopAudio() { player?.stop?.(); }
  export function copyVendor() { vendorBox?.copy?.(); }

  const media = $derived(asset ? asset.files.filter((f) => f.role !== 'companion') : []);
  const companions = $derived(asset ? asset.files.filter((f) => f.role === 'companion') : []);
  const chosen = $derived(asset?.files.find((f) => f.id === chosenId) ?? null);

  /** Variant choices: one entry per file, or per frame-variant for animations. */
  const variants = $derived.by(() => {
    if (!asset) return [];
    if (asset.kind === 'animation') {
      const seen = new Map();
      for (const f of media) if (!seen.has(f.variant)) seen.set(f.variant, f);
      return [...seen.values()].map((f) => ({ id: f.id, label: f.variant || f.ext, count: media.filter((m) => m.variant === f.variant).length }));
    }
    return media.map((f) => ({ id: f.id, label: [f.variant, f.ext].filter(Boolean).join(' · ') || f.relPath.split('/').pop(), file: f }));
  });

  const frames = $derived(
    asset?.kind === 'animation' && chosen
      ? media.filter((f) => f.variant === chosen.variant).sort((a, b) => (a.frameIndex ?? 0) - (b.frameIndex ?? 0)).map((f) => imageUrl(f))
      : [],
  );

  function imageUrl(f) {
    if (BROWSER_IMAGE.has(f.ext)) return rawUrl(f.id);
    if (CONVERTIBLE.has(f.ext)) return previewUrl(f.id);
    return null;
  }

  const w = $derived(chosen?.width ?? asset?.width);
  const h = $derived(chosen?.height ?? asset?.height);
  const pixelArt = $derived(w && h && Math.max(w, h) <= 128);
  const scale = $derived(zoom === 'fit' ? null : Number(zoom));
  const imgStyle = $derived(scale && w ? `width:${w * scale}px;height:${h * scale}px;max-width:none;max-height:none` : '');
  const imgClass = $derived(pixelArt || (scale && scale > 1) ? 'pixelated' : '');

  // Text docs and fonts
  $effect(() => {
    text = '';
    fontFamily = '';
    const f = chosen;
    if (!f) return;
    if (['txt', 'md', 'json', 'fnt', 'atlas', 'url', 'csv', 'xml', 'tsx', 'tmx'].includes(f.ext) && f.size < 512 * 1024) {
      fetch(rawUrl(f.id)).then((r) => r.text()).then((t) => (text = t.slice(0, 20000)));
    }
    if (['ttf', 'otf', 'woff', 'woff2'].includes(f.ext)) {
      const family = 'gab-font-' + f.id;
      new FontFace(family, `url(${rawUrl(f.id)})`).load().then((ff) => { document.fonts.add(ff); fontFamily = family; }).catch(() => {});
    }
  });

  async function copyPath() {
    try { await navigator.clipboard.writeText(chosen.absPath); } catch { /* ignore */ }
  }
</script>

{#if asset}
  <div class="detail">
    <div class="preview {bg === 'checker' ? 'checker' : ''}" style:background-color={bg === 'checker' ? null : bg === 'dark' ? '#111' : bg === 'light' ? '#fafafa' : '#ff00ff'}>
      {#if asset.kind === 'audio'}
        {#if chosen && BROWSER_AUDIO.has(chosen.ext)}
          <AudioPlayer bind:this={player} src={rawUrl(chosen.id)} size={chosen.size} {onplay} />
        {:else}
          <div class="none">No browser playback for .{chosen?.ext}</div>
        {/if}
      {:else if asset.kind === 'animation'}
        <AnimPlayer bind:this={anim} {frames} {imgClass} {imgStyle} />
      {:else if chosen && imageUrl(chosen)}
        <div class="stage" class:scroll={!!scale}>
          <img src={imageUrl(chosen)} alt={asset.name} class={imgClass} style={imgStyle || null} />
        </div>
      {:else if fontFamily}
        <div class="font" style:font-family={fontFamily}>
          <div style:font-size="32px">{sample}</div>
          <div style:font-size="18px">{sample}</div>
          <div style:font-size="12px">{sample}</div>
        </div>
      {:else if text}
        <pre class="text">{text}</pre>
      {:else}
        <div class="none">No preview for .{chosen?.ext}</div>
      {/if}
    </div>

    {#if asset.kind !== 'audio'}
      <div class="viewbar">
        {#if ['image', 'animation', 'vector', 'source'].includes(asset.kind)}
          <div class="seg">
            {#each ['fit', '1', '2', '4', '8'] as z}
              <button class:on={zoom === z} onclick={() => (zoom = z)}>{z === 'fit' ? 'Fit' : z + '×'}</button>
            {/each}
          </div>
          <div class="seg">
            {#each [['checker', '▦'], ['dark', '■'], ['light', '□'], ['magenta', '◆']] as [b, glyph]}
              <button class:on={bg === b} onclick={() => (bg = b)} title={b}>{glyph}</button>
            {/each}
          </div>
        {:else if fontFamily}
          <input type="text" bind:value={sample} aria-label="Sample text" />
        {/if}
      </div>
    {/if}

    <div class="info">
      <h2>{asset.name}</h2>
      <div class="where">
        <button class="link" onclick={() => onfilter({ id: asset.collectionId, name: asset.collection })}>{asset.collection}</button>
        <span class="muted">· {asset.sourceName}</span>
      </div>
      {#if asset.context}<div class="muted ctx">{asset.context}</div>{/if}

      <div class="actions">
        <button class="like" class:liked={asset.likes > 0} onclick={(e) => onlike(e.shiftKey ? -1 : 1)} title="Like (L). Shift-click to remove a like.">
          ♥ {asset.likes > 0 ? asset.likes : 'Like'}
        </button>
        {#if asset.likes > 0}<button onclick={() => onlike(-1)} title="Remove one like (Shift+L)">−</button>{/if}
        <span class="spacer"></span>
        {#if chosen}
          <button onclick={() => api.reveal(chosen.id)} title="Show in Explorer">Show in folder</button>
          <button onclick={copyPath} title={chosen.absPath}>Copy path</button>
        {/if}
        <button onclick={toggleHidden} title={asset.hidden ? 'Show in search results again' : 'Hide from search results (find again with is:hidden)'}>
          {asset.hidden ? 'Unhide' : 'Hide'}
        </button>
      </div>

      <dl>
        <dt>Kind</dt><dd>{asset.kind}{asset.kind === 'animation' ? ` · ${frames.length} frames` : ''}</dd>
        {#if w}<dt>Size</dt><dd>{w} × {h} px</dd>{/if}
        {#if chosen?.durationMs ?? asset.durationMs}<dt>Duration</dt><dd>{formatDuration(chosen?.durationMs ?? asset.durationMs)}</dd>{/if}
        {#if chosen?.sampleRate}<dt>Audio</dt><dd>{(chosen.sampleRate / 1000).toFixed(1)} kHz · {chosen.channels === 1 ? 'mono' : chosen.channels === 2 ? 'stereo' : chosen.channels + ' ch'}</dd>{/if}
        {#if chosen}<dt>File</dt><dd>{chosen.ext.toUpperCase()} · {formatSize(asset.kind === 'animation' ? media.filter((f) => f.variant === chosen.variant).reduce((n, f) => n + f.size, 0) : chosen.size)}</dd>{/if}
        <dt>License</dt>
        <dd>
          <button class="licbtn" onclick={() => (licenseOpen = !licenseOpen)} aria-expanded={licenseOpen} title="Collection license: click for details">
            <LicenseBadge spdx={asset.license?.spdx} level={asset.license?.level ?? 'red'} status={asset.licenseStatus} />
            <span class="caret">{licenseOpen ? '▾' : '▸'}</span>
          </button>
        </dd>
        {#if asset.timesVendored}<dt>Vendored</dt><dd>{asset.timesVendored}×</dd>{/if}
      </dl>

      {#if licenseOpen}
        <div class="box">
          <LicensePanel collectionId={asset.collectionId} onchange={() => { refresh(); }} />
        </div>
      {:else if asset.license?.warnings?.length}
        <div class="licwarn">{asset.license.warnings.join(' · ')}</div>
      {/if}

      <h4>Boards</h4>
      <div class="boards">
        {#each memberships as m (m.boardId)}
          <span class="bchip" title={m.note ?? ''}>
            <button class="link" onclick={() => onopenboard?.(m.boardId)}>{m.name}</button>
            <button class="x" onclick={() => removeFromBoard(m)} aria-label={`Remove from ${m.name}`} title={`Remove from ${m.name}`}>×</button>
          </span>
        {/each}
        <AddToBoard {boards} assetIds={[asset.id]} exclude={memberships.map((m) => m.boardId)} label={memberships.length ? 'Add to another…' : 'Add to board…'} onadded={addedToBoard} />
      </div>

      <h4>Classification</h4>
      <TagEditor {asset} onchange={updated} />

      {#if variants.length > 1}
        <h4>Variants</h4>
        <div class="variants">
          {#each variants as v (v.id)}
            <button class:on={chosen && (asset.kind === 'animation' ? asset.files.find((f) => f.id === v.id)?.variant === chosen.variant : v.id === chosen.id)}
                    onclick={() => (chosenId = v.id)} title={v.file?.relPath}>
              {v.label}{#if v.count} · {v.count}f{/if}{#if v.file?.width} · {v.file.width}px{/if}
            </button>
          {/each}
        </div>
      {/if}

      <div class="vendorwrap">
        <VendorBox bind:this={vendorBox} assetIds={[asset.id]} variants={chosen ? { [asset.id]: chosen.id } : {}} />
      </div>

      {#if companions.length}
        <h4>Companion files</h4>
        <ul class="files">{#each companions as f (f.id)}<li title={f.absPath}>{f.relPath.split('/').pop()}</li>{/each}</ul>
      {/if}
      {#if chosen}<div class="path muted" title={chosen.absPath}>{chosen.absPath}</div>{/if}
    </div>
  </div>
{/if}

<style>
  .detail { display: flex; flex-direction: column; }
  .preview {
    height: 320px; display: grid; grid-template-rows: minmax(0, 1fr); grid-template-columns: minmax(0, 1fr);
    place-items: center; position: relative; border-bottom: 1px solid var(--border); overflow: hidden;
  }
  .stage { width: 100%; height: 100%; display: grid; place-items: center; padding: 12px; overflow: hidden; }
  .stage.scroll { overflow: auto; place-items: safe center; }
  .stage img, .preview :global(.stage img) { max-width: 100%; max-height: 100%; object-fit: contain; }
  .stage img.pixelated:not([style]) { width: 100%; height: 100%; }
  .none { color: var(--muted); }
  .text { margin: 0; padding: 12px; width: 100%; height: 100%; overflow: auto; font-size: 11px; white-space: pre-wrap; background: var(--panel); color: var(--text); }
  .font { padding: 16px; display: flex; flex-direction: column; gap: 10px; background: var(--panel); color: var(--text); width: 100%; height: 100%; overflow: auto; }
  .viewbar { display: flex; gap: 8px; padding: 6px 12px; border-bottom: 1px solid var(--border); }
  .viewbar input { flex: 1; }
  .seg { display: flex; }
  .seg button { border-radius: 0; margin-left: -1px; padding: 2px 8px; }
  .seg button:first-child { border-radius: 6px 0 0 6px; }
  .seg button:last-child { border-radius: 0 6px 6px 0; }
  .info { padding: 12px 14px 20px; display: flex; flex-direction: column; gap: 8px; }
  h2 { margin: 0; font-size: 16px; word-break: break-word; }
  h4 { margin: 6px 0 0; font-size: 12px; text-transform: uppercase; letter-spacing: 0.04em; color: var(--muted); }
  .where { display: flex; gap: 6px; flex-wrap: wrap; }
  .link { background: none; border: none; padding: 0; color: var(--accent); }
  .ctx { font-size: 12px; word-break: break-word; }
  .actions { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
  .spacer { flex: 1; }
  .like { font-weight: 600; }
  .like.liked { background: var(--like); border-color: var(--like); color: #fff; }
  dl { display: grid; grid-template-columns: 80px 1fr; gap: 3px 10px; margin: 4px 0 0; }
  dt { color: var(--muted); }
  dd { margin: 0; }
  .variants { display: flex; flex-wrap: wrap; gap: 4px; }
  .variants button { font-size: 11px; padding: 2px 8px; }
  .vendorwrap { margin-top: 6px; padding: 10px; border: 1px solid var(--border); border-radius: 8px; background: var(--panel-2); }
  .files { margin: 0; padding-left: 18px; font-size: 12px; }
  .licbtn { display: inline-flex; gap: 4px; align-items: center; background: none; border: none; padding: 0; }
  .caret { color: var(--muted); font-size: 10px; }
  .box { padding: 10px; border: 1px solid var(--border); border-radius: 8px; background: var(--panel-2); }
  .licwarn { font-size: 11px; color: var(--muted); }
  .path { font-size: 11px; word-break: break-all; }
  .boards { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
  .bchip {
    display: inline-flex; align-items: center; gap: 2px; padding: 1px 2px 1px 8px;
    border: 1px solid var(--border); border-radius: 999px; background: var(--panel-2); font-size: 12px;
  }
  .bchip .x { background: none; border: none; padding: 0 5px; color: var(--muted); }
</style>
