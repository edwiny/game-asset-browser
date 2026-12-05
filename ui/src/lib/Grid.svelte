<script>
  import { thumbUrl, formatDuration } from './api.js';

  let { items = [], selectedIndex = -1, basket, onselect, onhover, onleave, onmore, columns = $bindable(1) } = $props();

  const CARD = 150;
  const GAP = 10;
  let width = $state(0);
  let sentinel;
  let scroller;
  const failed = new Set();

  $effect(() => {
    columns = Math.max(1, Math.floor((width - 24 + GAP) / (CARD + GAP)));
  });

  $effect(() => {
    if (!sentinel) return;
    const io = new IntersectionObserver((entries) => entries.some((e) => e.isIntersecting) && onmore(), { root: scroller, rootMargin: '600px' });
    io.observe(sentinel);
    return () => io.disconnect();
  });

  // Keep the keyboard selection in view.
  $effect(() => {
    const el = scroller?.querySelector(`[data-index="${selectedIndex}"]`);
    el?.scrollIntoView({ block: 'nearest' });
  });

  const icon = (kind) => ({ audio: '♪', font: 'Aa', doc: '📄', archive: '🗜', model: '◆', other: '•', vector: '✎', source: '✎' })[kind] ?? '▦';
</script>

<div class="scroller" bind:this={scroller} bind:clientWidth={width}>
  <div class="grid" style:grid-template-columns="repeat(auto-fill, minmax({CARD}px, 1fr))">
    {#each items as item, i (item.id)}
      <button
        class="card"
        class:selected={i === selectedIndex}
        class:inbasket={basket.has(item.id)}
        data-index={i}
        onclick={(e) => onselect(i, e)}
        onmousedown={(e) => e.shiftKey && e.preventDefault()}
        onmouseenter={() => onhover(item)}
        onmouseleave={onleave}
        title={`${item.name}\n${item.collection}${item.context ? ' / ' + item.context : ''}`}
      >
        <div class="thumb" class:checker={item.kind !== 'audio'}>
          {#if item.kind === 'audio'}
            <div class="audio">
              <span class="glyph">♪</span>
              <span class="dur">{formatDuration(item.durationMs)}</span>
            </div>
          {:else if failed.has(item.id) || ['doc', 'archive', 'other', 'model', 'font'].includes(item.kind)}
            <span class="glyph">{icon(item.kind)}</span>
          {:else}
            <img
              src={thumbUrl(item.id)}
              alt=""
              loading="lazy"
              class:pixelated={item.width && Math.max(item.width, item.height) <= 96}
              onerror={(e) => { failed.add(item.id); e.currentTarget.replaceWith(Object.assign(document.createElement('span'), { className: 'glyph', textContent: icon(item.kind) })); }}
            />
          {/if}
          <div class="badges">
            {#if item.kind === 'animation'}<span class="badge">▶ {item.frameCount}</span>{/if}
            {#if item.variantCount > 1 && item.kind !== 'animation'}<span class="badge">×{item.variantCount}</span>{/if}
            {#if item.ext}<span class="badge ext">{item.ext}</span>{/if}
          </div>
          {#if item.likes}<span class="likes">♥ {item.likes}</span>{/if}
          {#if item.aiPending}<span class="ai" title="AI suggestions waiting for review">AI</span>{/if}
        </div>
        <div class="label">
          <div class="name">{item.name}</div>
          <div class="sub muted">
            <span class="lic {item.licenseLevel ?? 'red'}" title={`License: ${item.license ?? 'unknown'} (${item.licenseStatus ?? 'unknown'})`}></span>
            <span class="coll">{item.collection}</span>
          </div>
        </div>
      </button>
    {/each}
  </div>
  <div bind:this={sentinel} class="sentinel"></div>
</div>

<style>
  .scroller { flex: 1; overflow: auto; padding: 0 12px 12px; min-height: 0; }
  .grid { display: grid; gap: 10px; }
  .card {
    display: flex; flex-direction: column; padding: 0; text-align: left; overflow: hidden;
    background: var(--panel); border: 1px solid var(--border); border-radius: 8px; box-shadow: var(--shadow);
    content-visibility: auto; contain-intrinsic-size: 150px 190px;
  }
  .card:hover { background: var(--card-hover); }
  .card.selected { outline: 2px solid var(--selected); outline-offset: -1px; }
  .card.inbasket .thumb::after {
    content: '✓'; position: absolute; left: 6px; top: 6px; background: var(--accent); color: var(--accent-text);
    border-radius: 999px; width: 18px; height: 18px; display: grid; place-items: center; font-size: 11px; font-weight: 700;
  }
  .thumb { position: relative; aspect-ratio: 1; display: grid; place-items: center; overflow: hidden; }
  .thumb img { max-width: 88%; max-height: 88%; object-fit: contain; }
  .thumb img.pixelated { width: 70%; height: 70%; }
  :global(.thumb .glyph), .glyph { font-size: 34px; color: var(--muted); }
  .audio {
    display: flex; flex-direction: column; align-items: center; gap: 4px; width: 100%; height: 100%;
    justify-content: center; background: linear-gradient(160deg, var(--panel-2), var(--panel));
  }
  .dur { font-variant-numeric: tabular-nums; color: var(--muted); }
  .badges { position: absolute; right: 5px; bottom: 5px; display: flex; gap: 3px; }
  .badge {
    background: rgba(0, 0, 0, 0.55); color: #fff; border-radius: 4px; padding: 0 5px; font-size: 10px; line-height: 16px;
  }
  .badge.ext { text-transform: uppercase; }
  .likes {
    position: absolute; right: 5px; top: 5px; background: var(--like); color: #fff; border-radius: 999px;
    padding: 0 6px; font-size: 11px; font-weight: 600; line-height: 17px;
  }
  .label { padding: 6px 8px 7px; min-width: 0; }
  .name, .sub { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .name { font-weight: 500; }
  .sub { font-size: 11px; display: flex; gap: 5px; align-items: center; }
  .coll { overflow: hidden; text-overflow: ellipsis; }
  .lic { width: 7px; height: 7px; border-radius: 50%; flex: none; background: var(--lic-red); }
  .lic.green { background: var(--lic-green); }
  .lic.blue { background: var(--lic-blue); }
  .lic.amber { background: var(--lic-amber); }
  .ai {
    position: absolute; left: 5px; bottom: 5px; border: 1px dashed var(--ai); color: var(--ai); background: var(--panel);
    border-radius: 4px; padding: 0 4px; font-size: 10px; font-weight: 700; line-height: 15px;
  }
  .sentinel { height: 1px; }
</style>
