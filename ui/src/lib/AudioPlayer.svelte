<script>
  import { formatDuration } from './api.js';

  let { src, size = 0, onplay } = $props();

  const MAX_DECODE_BYTES = 40 * 1024 * 1024;
  let audio = $state();
  let canvas = $state();
  let playing = $state(false);
  let loop = $state(false);
  let current = $state(0);
  let duration = $state(0);
  let peaks = $state(null);
  let volume = $state(0.8);

  export function toggle() {
    if (!audio) return;
    if (audio.paused) { onplay?.(); audio.play().catch(() => {}); } else audio.pause();
  }
  export function stop() { audio?.pause(); }

  // Decode once per source to draw a waveform (skipped for very large music files).
  $effect(() => {
    const url = src;
    peaks = null;
    current = 0;
    if (!url || size > MAX_DECODE_BYTES) return;
    const ctrl = new AbortController();
    (async () => {
      try {
        const buf = await (await fetch(url, { signal: ctrl.signal })).arrayBuffer();
        const ctx = new (window.OfflineAudioContext || window.webkitOfflineAudioContext)(1, 1, 44100);
        const decoded = await ctx.decodeAudioData(buf);
        if (ctrl.signal.aborted) return;
        const data = decoded.getChannelData(0);
        const n = 400;
        const step = Math.max(1, Math.floor(data.length / n));
        const out = new Float32Array(n);
        for (let i = 0; i < n; i++) {
          let max = 0;
          const end = Math.min(data.length, (i + 1) * step);
          for (let j = i * step; j < end; j++) { const v = Math.abs(data[j]); if (v > max) max = v; }
          out[i] = max;
        }
        peaks = out;
      } catch { /* undecodable: plain progress bar */ }
    })();
    return () => ctrl.abort();
  });

  $effect(() => {
    if (!canvas) return;
    const progress = duration ? current / duration : 0;
    const dpr = window.devicePixelRatio || 1;
    const w = canvas.clientWidth, h = canvas.clientHeight;
    canvas.width = w * dpr; canvas.height = h * dpr;
    const g = canvas.getContext('2d');
    g.scale(dpr, dpr);
    const css = getComputedStyle(canvas);
    const base = css.getPropertyValue('--muted').trim() || '#888';
    const accent = css.getPropertyValue('--accent').trim() || '#4f6bed';
    g.clearRect(0, 0, w, h);
    if (peaks) {
      const bw = w / peaks.length;
      const peakMax = Math.max(0.01, ...peaks);
      peaks.forEach((p, i) => {
        const bh = Math.max(1, (p / peakMax) * (h - 4));
        g.fillStyle = i / peaks.length < progress ? accent : base;
        g.globalAlpha = i / peaks.length < progress ? 1 : 0.55;
        g.fillRect(i * bw, (h - bh) / 2, Math.max(1, bw - 0.5), bh);
      });
    } else {
      g.fillStyle = base; g.globalAlpha = 0.3; g.fillRect(0, h / 2 - 2, w, 4);
      g.fillStyle = accent; g.globalAlpha = 1; g.fillRect(0, h / 2 - 2, w * progress, 4);
    }
  });

  function seek(e) {
    if (!audio || !duration) return;
    const r = canvas.getBoundingClientRect();
    audio.currentTime = ((e.clientX - r.left) / r.width) * duration;
    if (audio.paused) toggle();
  }
</script>

<div class="player">
  <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
  <canvas bind:this={canvas} onclick={seek} title="Click to seek"></canvas>
  <div class="controls">
    <button class="play" onclick={toggle} aria-label={playing ? 'Pause' : 'Play'}>{playing ? '❚❚' : '▶'}</button>
    <span class="time">{formatDuration(current * 1000)} / {formatDuration(duration * 1000)}</span>
    <label><input type="checkbox" bind:checked={loop} /> Loop</label>
    <input class="vol" type="range" min="0" max="1" step="0.01" bind:value={volume} aria-label="Volume" />
  </div>
  <audio
    bind:this={audio}
    {src}
    {loop}
    bind:volume
    preload="metadata"
    onplay={() => (playing = true)}
    onpause={() => (playing = false)}
    onended={() => (playing = false)}
    ontimeupdate={() => (current = audio.currentTime)}
    onloadedmetadata={() => (duration = audio.duration)}
  ></audio>
</div>

<style>
  .player { display: flex; flex-direction: column; gap: 8px; width: 100%; padding: 12px; }
  canvas { width: 100%; height: 90px; cursor: pointer; }
  .controls { display: flex; gap: 10px; align-items: center; }
  .play { width: 40px; height: 32px; font-size: 14px; }
  .time { font-variant-numeric: tabular-nums; color: var(--muted); min-width: 90px; }
  label { display: flex; gap: 4px; align-items: center; color: var(--muted); }
  .vol { flex: 1; max-width: 110px; margin-left: auto; }
</style>
