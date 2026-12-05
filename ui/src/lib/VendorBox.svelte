<script>
  import { api, prefs } from './api.js';

  let { assetIds = [], variants = {}, compact = false } = $props();

  let dest = $state(prefs.get('vendor.dest', ''));
  let keepStructure = $state(prefs.get('vendor.keepStructure', false));
  let manifest = $state(prefs.get('vendor.manifest', true));
  let script = $state('');
  let showScript = $state(false);
  let message = $state('');
  let warnings = $state([]);
  let busy = $state(false);

  $effect(() => prefs.set('vendor.dest', dest));
  $effect(() => prefs.set('vendor.keepStructure', keepStructure));
  $effect(() => prefs.set('vendor.manifest', manifest));

  async function writeClipboard(text) {
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      const ta = Object.assign(document.createElement('textarea'), { value: text });
      document.body.append(ta);
      ta.select();
      document.execCommand('copy');
      ta.remove();
    }
  }

  export async function copy() {
    if (!assetIds.length || busy) return;
    busy = true;
    try {
      const res = await api.vendor({ assetIds, variants, dest, keepStructure, manifest, record: true });
      script = res.script;
      warnings = res.warnings ?? [];
      await writeClipboard(res.script);
      message = `Copied — paste in your project folder (${res.fileCount} file${res.fileCount === 1 ? '' : 's'})`;
    } catch (e) {
      message = 'Failed: ' + e.message;
    } finally {
      busy = false;
      setTimeout(() => (message = ''), 4000);
    }
  }
</script>

<div class="vendor" class:compact>
  {#if !compact}<h4>Vendor into a project</h4>{/if}
  <div class="row">
    <input type="text" placeholder="Destination (blank = current folder)" bind:value={dest} title="Relative to the folder you run the snippet in, or an absolute path" />
    <button class="primary" onclick={copy} disabled={busy || !assetIds.length} title="Copies a PowerShell snippet (V)">
      ⧉ Copy vendor snippet{assetIds.length > 1 ? ` (${assetIds.length})` : ''}
    </button>
  </div>
  <div class="row opts">
    <label><input type="checkbox" bind:checked={keepStructure} /> Pack subfolder</label>
    <label><input type="checkbox" bind:checked={manifest} /> Credits in ASSETS.md</label>
    {#if !compact && script}<button class="link" onclick={() => (showScript = !showScript)}>{showScript ? 'Hide' : 'Show'} snippet</button>{/if}
  </div>
  {#if message}<div class="msg">{message}</div>{/if}
  {#if warnings.length && !compact}<ul class="warn" title="Also included as comments in the snippet">{#each warnings as w}<li>{w}</li>{/each}</ul>{/if}
  {#if showScript && script && !compact}<pre>{script}</pre>{/if}
</div>

<style>
  .vendor { display: flex; flex-direction: column; gap: 6px; }
  .vendor.compact { flex-direction: row; flex-wrap: wrap; align-items: center; gap: 6px 10px; }
  h4 { margin: 0; font-size: 12px; text-transform: uppercase; letter-spacing: 0.04em; color: var(--muted); }
  .row { display: flex; gap: 6px; align-items: center; }
  .row input[type='text'] { flex: 1; min-width: 120px; }
  .opts { gap: 12px; color: var(--muted); font-size: 12px; }
  .opts label { display: flex; gap: 4px; align-items: center; }
  .link { background: none; border: none; color: var(--accent); padding: 0; margin-left: auto; }
  .msg { color: var(--accent); font-size: 12px; }
  .warn { margin: 0; padding-left: 18px; font-size: 11px; color: var(--warn); }
  pre {
    margin: 0; padding: 8px; background: var(--panel-2); border: 1px solid var(--border); border-radius: 6px;
    font-size: 11px; white-space: pre-wrap; word-break: break-all; max-height: 220px; overflow: auto;
  }
</style>
