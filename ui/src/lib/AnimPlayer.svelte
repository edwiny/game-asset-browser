<script>
  import { prefs } from './api.js';

  let { frames = [], imgClass = '', imgStyle = '' } = $props();

  let fps = $state(prefs.get('anim.fps', 12));
  let index = $state(0);
  let playing = $state(true);

  $effect(() => prefs.set('anim.fps', fps));

  // Preload so playback doesn't flicker.
  $effect(() => {
    index = 0;
    for (const f of frames) new Image().src = f;
  });

  $effect(() => {
    if (!playing || frames.length < 2) return;
    const t = setInterval(() => (index = (index + 1) % frames.length), 1000 / fps);
    return () => clearInterval(t);
  });

  export function toggle() { playing = !playing; }
</script>

<div class="anim">
  <div class="stage">
    {#if frames.length}<img src={frames[index]} alt="frame {index}" class={imgClass} style={imgStyle || null} />{/if}
  </div>
  <div class="controls">
    <button onclick={toggle} aria-label={playing ? 'Pause' : 'Play'}>{playing ? '❚❚' : '▶'}</button>
    <input type="range" min="0" max={Math.max(0, frames.length - 1)} bind:value={index} onpointerdown={() => (playing = false)} aria-label="Frame" />
    <span class="muted">{index + 1}/{frames.length}</span>
    <label class="muted">fps <input type="number" min="1" max="60" bind:value={fps} /></label>
  </div>
</div>

<style>
  .anim { display: flex; flex-direction: column; width: 100%; height: 100%; }
  .stage { flex: 1; display: grid; place-items: safe center; overflow: auto; min-height: 0; padding: 8px; }
  .stage img:not([style]) { max-width: 100%; max-height: 100%; object-fit: contain; }
  .stage img.pixelated:not([style]) { width: 100%; height: 100%; }
  .controls { display: flex; gap: 8px; align-items: center; padding: 6px 10px; background: var(--panel); border-top: 1px solid var(--border); }
  .controls input[type='range'] { flex: 1; }
  .controls input[type='number'] { width: 48px; }
  span { font-variant-numeric: tabular-nums; min-width: 48px; }
</style>
