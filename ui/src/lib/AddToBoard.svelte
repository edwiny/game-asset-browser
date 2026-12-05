<script>
  import { api } from './api.js';
  import { focusOnMount } from './actions.js';

  /**
   * "Add to board…" picker: adds assetIds to an existing board, or creates a new board containing them.
   * onadded(board, result) runs after either; result is { added, alreadyOnBoard, created? }.
   */
  let { boards = [], assetIds = [], exclude = [], label = 'Add to board…', onadded } = $props();

  let creating = $state(false);
  let newName = $state('');
  let busy = $state(false);
  let error = $state('');

  const choices = $derived(boards.filter((b) => !exclude.includes(b.id)));

  async function run(fn) {
    busy = true;
    error = '';
    try {
      await fn();
    } catch (e) {
      error = e.message;
      setTimeout(() => (error = ''), 4000);
    } finally {
      busy = false;
    }
  }

  function onchange(e) {
    const v = e.currentTarget.value;
    e.currentTarget.value = '';
    if (v === 'new') { creating = true; return; }
    const b = boards.find((x) => String(x.id) === v);
    if (b) run(async () => onadded?.(b, await api.addToBoard(b.id, assetIds)));
  }

  function create() {
    const name = newName.trim();
    if (!name) return;
    run(async () => {
      const b = await api.createBoard(name, assetIds);
      creating = false;
      newName = '';
      onadded?.(b, { added: b.itemCount, alreadyOnBoard: 0, created: true });
    });
  }

  function cancel() {
    creating = false;
    newName = '';
  }
</script>

<span class="atb">
  {#if creating}
    <form onsubmit={(e) => { e.preventDefault(); create(); }}>
      <input type="text" bind:value={newName} placeholder="New board name" maxlength="100" aria-label="New board name" use:focusOnMount
             onkeydown={(e) => e.key === 'Escape' && cancel()} />
      <button type="submit" disabled={busy || !newName.trim()}>Create</button>
      <button type="button" onclick={cancel}>Cancel</button>
    </form>
  {:else}
    <select {onchange} disabled={busy || !assetIds.length} aria-label="Add to board" title="Add to a board, or start a new one">
      <option value="">{label}</option>
      {#each choices as b (b.id)}<option value={String(b.id)}>{b.name} ({b.itemCount})</option>{/each}
      <option value="new">＋ New board…</option>
    </select>
  {/if}
  {#if error}<span class="error">{error}</span>{/if}
</span>

<style>
  .atb { display: inline-flex; gap: 6px; align-items: center; }
  form { display: flex; gap: 4px; }
  input { width: 160px; }
  select { max-width: 200px; }
  .error { color: var(--like); font-size: 12px; }
</style>
